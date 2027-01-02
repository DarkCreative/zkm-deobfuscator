package com.zkmdeobf;

import org.objectweb.asm.tree.*;

import java.util.*;

public final class Pipeline {
    private Pipeline() {}

    public record Stats(int strPatched, List<String> strSkipped, int intPatched,
                        List<String> intUnresolved, int handlersRemoved,
                        int flowFolded, int deadRemoved, int refInlined,
                        int paramCalls, int paramCallees, int renamed, int classes,
                        int saltedGroups, int refUnresolved, int strGuessed) {}
    public record Result(Map<String, byte[]> jar, Stats stats, boolean verified, String verifyLog) {}

    /**
     * Legacy entry point: configuration is read from {@code zkmdeobf.*} system
     * properties via {@link Config#fromSystemProperties()}. Dynamic recovery is
     * OFF unless {@code zkmdeobf.dyn=true} is set explicitly.
     */
    @Deprecated
    public static Result deobfuscateJar(String input) throws Exception {
        return deobfuscateJar(input, Config.fromSystemProperties());
    }

    /**
     * Runs the full pipeline over {@code input} with an explicit, typed
     * configuration. When {@link Config#dynamicRecovery()} is false no code
     * from the input jar is loaded or executed.
     */
    public static Result deobfuscateJar(String input, Config config) throws Exception {
        Map<String, ClassNode> classes = ClassIO.readJar(input);
        Map<String, byte[]> raw = ClassIO.readRaw(input);
        // Recover ZKM's per-method seed before anything mutates the classes: the
        // value only reaches a method through a parameter, so it has to be
        // derived from the whole call graph while the code is still intact.
        Map<String, Map<Integer, Object>> seeds;
        try {
            seeds = SeedResolver.resolve(classes);
        } catch (Throwable t) {
            seeds = Map.of();
        }
        int strP = 0, intP = 0, handR = 0, fold = 0, dead = 0, refIn = 0, strSaltedGroups = 0, strGuessed = 0;
        List<String> strSkip = new ArrayList<>(), intUnres = new ArrayList<>();
        DynamicRecovery dyn = config.dynamicRecovery()
                ? DynamicRecovery.create(java.nio.file.Path.of(input)) : null;
        Map<String, ClassNode> finalClasses = classes;
        StaticEmulator emulator = new StaticEmulator(ClassIO.readJar(input));
        boolean doRename = false;
        int renamed = 0, paramCalls = 0, paramCallees = 0, refUnresolved = 0;
        try {
            boolean usesReflection = !Renamer.reflectiveNames(classes).isEmpty();
            for (Map.Entry<String, ClassNode> e : classes.entrySet()) {
                ClassNode cn = e.getValue();
                try {

                for (MethodNode mm : cn.methods) Rewriter.inlineJsr(mm);

                // Salted (III) decryptors first: those call sites hide their
                // arguments behind arithmetic, so the literal matchers below
                // would never see them.
                try {
                    StringRecovery.Result sr = StringRecovery.recover(cn, dyn, classSeeds(seeds, cn),
                            emulator.onlyEncryptedTable(cn));
                    strP += sr.patched();
                    strSaltedGroups += sr.groups();
                    strGuessed += sr.guessed();
                    if (sr.unresolved() > 0) strSkip.addAll(sr.notes());
                } catch (Throwable t) {
                    strSkip.add(cn.name + " string-recovery-error:" + t.getClass().getSimpleName());
                }

                // Values come from running the code (--dyn) or emulating it;
                // a site neither can answer stays encrypted and is reported.
                for (String lkDesc : new String[]{"(II)Ljava/lang/String;", "(III)Ljava/lang/String;"}) {
                    for (MethodNode m : cn.methods) {
                        for (StringDecryptor.LookupSite s : StringDecryptor.lookupSites(cn, m, lkDesc)) {
                            String pl = null;
                            if (dyn != null) pl = dyn.invokeLookup(cn, s);
                            if (pl == null && s.invoke() instanceof MethodInsnNode mi) {
                                Object[] args = lkDesc.startsWith("(III")
                                        ? new Object[]{s.encIdx(), s.key(), s.extra()}
                                        : new Object[]{s.encIdx(), s.key()};
                                if (emulator.invoke(mi.owner, mi.name, mi.desc, args) instanceof String v) pl = v;
                            }
                            if (pl == null) { strSkip.add(cn.name + "::" + s.mName() + " lookup-unresolved"); continue; }
                            if (Rewriter.patchCallSite(m, s.from(), s.invoke(), pl)) strP++;
                            else strSkip.add(cn.name + "::" + s.mName() + " unsafe-range");
                        }
                    }
                }

                for (MethodNode m : cn.methods) {
                    for (StringDecryptor.IJStringSite s : StringDecryptor.ijStringSites(cn, m)) {
                        String pl = null;
                        if (dyn != null) pl = dyn.invokeString(cn, s);
                        if (pl == null && s.invoke() instanceof MethodInsnNode mi
                                && emulator.invoke(mi.owner, mi.name, mi.desc, s.arg(), s.key()) instanceof String v)
                            pl = v;
                        if (pl == null) { strSkip.add(cn.name + "::" + s.mName() + " des-unresolved"); continue; }
                        if (Rewriter.patchCallSite(m, s.from(), s.invoke(), pl)) strP++;
                        else strSkip.add(cn.name + "::" + s.mName() + " unsafe-range");
                    }
                }

                Map<String, List<String>> dynTables = new HashMap<>();
                for (MethodNode m : cn.methods) {
                    for (StringDecryptor.FieldSite s : StringDecryptor.fieldArraySites(cn, m)) {
                        String pl = null;
                        if (dyn != null)
                            pl = dyn.tableValue(cn, dynTables, s.field(), s.idx());
                        if (pl == null) {
                            List<String> table = emulator.table(cn.name, s.field());
                            if (table != null && s.idx() >= 0 && s.idx() < table.size())
                                pl = table.get(s.idx());
                        }
                        if (pl == null) { strSkip.add(cn.name + "::" + s.mName() + " table-missing"); continue; }
                        if (Rewriter.patchCallSite(m, s.from(), s.to(), pl)) strP++;
                        else strSkip.add(cn.name + "::" + s.mName() + " unsafe-range");
                    }
                }

                for (MethodNode m : cn.methods) {
                    for (StringDecryptor.StrFieldSite s : StringDecryptor.stringFieldSites(cn, m)) {
                        String pl = dyn == null ? null : dyn.stringValue(cn, s.field());
                        if (pl == null) pl = emulator.string(cn.name, s.field());
                        if (pl == null) { strSkip.add(cn.name + "::" + s.mName() + " field-missing"); continue; }
                        if (Rewriter.patchCallSite(m, s.getstatic(), s.getstatic(), pl)) strP++;
                        else strSkip.add(cn.name + "::" + s.mName() + " unsafe-range");
                    }
                }

                for (MethodNode m : cn.methods) {
                    List<IntRecovery.Site> sites = new ArrayList<>();
                    Map<Integer, Object> seed = seedFor(seeds, cn, m);
                    sites.addAll(IntRecovery.sites(cn, m, "(IJ)I", seed));
                    sites.addAll(IntRecovery.sites(cn, m, "(IJ)J", seed));
                    java.util.Set<AbstractInsnNode> handled = new java.util.HashSet<>();
                    // One method has one seed, so a seed that produces a value
                    // contradicting the real lookup is wrong for every site in
                    // the method. Nothing from it is written.
                    boolean seedSuspect = false;
                    for (IntRecovery.Site s : sites) {
                        if (s.invoke() != null) handled.add(s.invoke());
                        Object stat = s.invoke() instanceof MethodInsnNode mi
                                ? emulator.invoke(mi.owner, mi.name, mi.desc, s.arg(), s.key())
                                : null;
                        Object run = dyn == null ? null : dyn.invokeIntLong(cn, m, s);
                        if (stat != null && run != null && !stat.equals(run)) {
                            // The static value contradicts what the real lookup
                            // returns: the key (and with it the seed) is wrong.
                            seedSuspect = true;
                            intUnres.add(cn.name + "::" + s.mName() + " seed-conflict");
                            continue;
                        }
                        Object v = stat != null ? stat : run;
                        if (v == null || seedSuspect) {
                            intUnres.add(cn.name + "::" + s.mName() + "@" + s.arg());
                            continue;
                        }
                        boolean ok;
                        if (s.hasGap()) {
                            ok = Rewriter.patchCallSiteKeepMiddle(m, s.from(),
                                    s.keyPush(), s.invoke(), v);
                        } else {
                            ok = Rewriter.patchCallSite(m, s.from(), s.invoke(), v);
                        }
                        if (ok) intP++;
                        else {
                            intUnres.add(cn.name + "::" + s.mName() + "@" + s.arg() + " unsafe");
                            seedSuspect = true;
                        }
                    }
                    // Sites whose key is threaded through a parameter cannot be
                    // folded at all; report them so the run does not look clean.
                    intUnres.addAll(IntRecovery.opaqueSites(cn, m, handled, seed));
                }

                java.util.Set<String> reflectiveForFlow =
                        Renamer.reflectiveNames(classes);
                for (MethodNode m : cn.methods) handR += Rewriter.stripFakeHandlers(cn, m);
                Map<String, String> gg = FlowSimplifier.trivialGetters(cn);
                for (int round = 0; round < 2; round++) {
                    Map<String, FlowSimplifier.Const> cc = round == 0
                            ? FlowSimplifier.clinitConstants(cn, classes)
                            : new HashMap<>(FlowSimplifier.unwrittenDefaultsFiltered(classes, reflectiveForFlow));
                    if (round == 1) cc.putAll(FlowSimplifier.clinitConstants(cn, classes));
                    for (MethodNode m : cn.methods) {
                        Map<Integer, Object> foldSeed = seedFor(seeds, cn, m);
                        fold += FlowSimplifier.foldMethod(cn, m, cc, gg, foldSeed);
                        fold += Rewriter.stripNops(m);
                        fold += Rewriter.propagateCopies(classes, cn, m);
                        fold += Rewriter.removeDeadStores(cn, m);
                        fold += FlowSimplifier.foldMethod(cn, m, cc, gg, foldSeed);
                        Rewriter.collapseGotos(m);
                        dead += Rewriter.removeDeadCode(m);
                    }
                }

                for (MethodNode m : cn.methods) {
                    for (ReferenceResolver.IndySite s
                            : ReferenceResolver.indySites(classes, cn, m)) {
                        long[] keys = keysOf(s);
                        if (keys == null) continue;
                        ReferenceResolver.Resolved r =
                                ReferenceResolver.resolveStatic(classes, dyn, s.resolverClass(), keys);
                        if (r == null && dyn != null)
                            r = ReferenceResolver.resolve(dyn, s.resolverClass(), keys);
                        if (r == null) continue;
                        if (ReferenceResolver.inlineIndy(m, s.indy(), s.keyPushes(), r)) refIn++;
                    }
                }
                } catch (Throwable t) {
                    strSkip.add(cn.name + " class-error:" + t.getClass().getSimpleName());
                }
            }

            // A reflective call site that stayed unresolved finds its target by
            // the original name and signature at run time. Renaming, signature
            // rewrites and member removal would then break a working program,
            // so those whole-program passes are skipped.
            refUnresolved = unresolvedReferences(classes);
            if (refUnresolved == 0) {
                ChangeLogMap changelog = null;
                if (config.changelog() != null) {
                    try {
                        changelog = ChangeLogMap.parse(config.changelog().toString());
                    } catch (Throwable t) {
                        strSkip.add("changelog-error:" + t.getClass().getSimpleName());
                    }
                }
                Set<String> manufactured = changelog == null
                        ? Set.of() : changelog.manufacturedFields;

                Set<String> regenedAll = new HashSet<>();            Set<String> origFields = changelog == null ? null : changelog.originalFields;
                try {
                    dead += Rewriter.removeDeadMethods(classes);
                    try {
                        java.util.Set<String> reflOpt = Renamer.reflectiveNames(classes);
                        fold += FlowSimplifier.optimisticFoldFiltered(classes, reflOpt);
                    } catch (Throwable t) {
                        strSkip.add("optimistic-phase-error");
                    }
                    Set<String> regened = new HashSet<>();
                    for (ClassNode cn : classes.values()) {
                        try {
                            if (ClinitRegenerator.regenerate(cn, classes, dyn)) {
                                dead++;
                                regened.add(cn.name);
                                regenedAll.add(cn.name);
                            }
                        } catch (Throwable t) {
                            strSkip.add(cn.name + " clinit-regen-error");
                        }
                    }
                    dead += Rewriter.removeDeadMethods(classes);
                    dead += Rewriter.removeDeadMethods(classes);

                    try {
                        dead += Rewriter.stripClinitLocalStatics(classes,
                                changelog == null ? null : changelog.originalFields);
                    } catch (Throwable t) {
                        strSkip.add("clinit-local-error");
                    }

                    try {
                        dead += Rewriter.stripDeadClinitWrites(classes);
                    } catch (Throwable t) {
                        strSkip.add("clinit-write-cleanup-error");
                    }

                    try {
                        dead += Rewriter.removeDeadClinits(classes, usesReflection);
                    } catch (Throwable t) {
                        strSkip.add("dead-clinit-error");
                    }

                    try {
                        dead += Rewriter.removeDeadResolverClasses(classes);
                    } catch (Throwable t) {
                        strSkip.add("resolver-cleanup-error");
                    }
                    dead += Rewriter.removeDeadFields(classes, regened, manufactured, origFields);
                } catch (Throwable t) {
                    strSkip.add("global-cleanup-error");
                }

                try {
                Map<String, String> newDescs = new HashMap<>();
                Map<ParamRestorer.Plan, ClassNode> plans = new LinkedHashMap<>();
                for (ClassNode cn : classes.values()) {
                    try {
                        for (MethodNode m : cn.methods) {
                            ParamRestorer.Plan p = ParamRestorer.analyze(cn, m);
                            if (p != null) {
                                plans.put(p, cn);
                                newDescs.put(cn.name + "." + m.name + m.desc, p.newDesc());
                            }
                        }
                    } catch (Throwable t) {
                        strSkip.add(cn.name + " param-analysis-error");
                    }
                }
                try {
                    ParamRestorer.retainConsistent(classes, plans, newDescs);
                } catch (Throwable t) {
                    strSkip.add("param-consistency-error");
                }
                try {
                    ParamRestorer.retainRewritable(classes, plans, newDescs);
                } catch (Throwable t) {
                    strSkip.add("param-caller-check-error:" + t.getClass().getSimpleName());
                }
                try {
                    int paramCalls0 = ParamRestorer.rewriteCallers(classes, newDescs);
                    paramCalls += paramCalls0;
                } catch (Throwable t) {
                    strSkip.add("param-caller-error");
                }
                int paramCallees0 = 0;
                for (Map.Entry<ParamRestorer.Plan, ClassNode> e : plans.entrySet()) {
                    try {
                        if (ParamRestorer.rewriteCallee(e.getValue(), e.getKey())) paramCallees0++;
                    } catch (Throwable t) {
                        strSkip.add(e.getValue().name + " param-callee-error");
                    }
                }
                paramCallees += paramCallees0;
                } catch (Throwable t) {
                    strSkip.add("param-phase-error:" + t.getClass().getSimpleName());
                }

                try {
                    dead += Rewriter.inlineNeverWrittenStatics(classes, usesReflection);
                    dead += Rewriter.removeDeadFields(classes, regenedAll, manufactured, origFields);
                } catch (Throwable t) {
                    strSkip.add("never-written-error:" + t.getClass().getSimpleName());
                }

                try {

                    java.util.Set<String> scalarKeys =
                            Rewriter.inlinedScalarCandidates(classes, origFields);
                    if (!scalarKeys.isEmpty()) {
                        java.util.Map<String, Object> dynScalars =
                                Rewriter.dynamicScalarStatics(classes, dyn, scalarKeys);
                        dead += Rewriter.inlineScalarStatics(classes, scalarKeys, dynScalars);
                    }
                    dead += Rewriter.removeDeadMethods(classes);
                    dead += Rewriter.stripClinitLocalStatics(classes, origFields);
                    dead += Rewriter.stripDeadClinitWrites(classes);
                    dead += Rewriter.removeDeadFields(classes, regenedAll, manufactured, origFields);
                    dead += Rewriter.removeDeadMethods(classes);
                    dead += Rewriter.removeDeadFields(classes, regenedAll, manufactured, origFields);
                } catch (Throwable t) {
                    strSkip.add("final-field-cleanup-error:" + t.getClass().getSimpleName());
                }

                try {
                    // Cutting one dead argument makes more of them dead, so the
                    // neutralisation and the cleanup that exposes the next link
                    // alternate until nothing changes.
                    java.util.Set<String> reflOpt2 = Renamer.reflectiveNames(classes);
                    int deadBefore = dead;
                    for (int round = 0; round < 40; round++) {
                        int cut;
                        int foldBefore = fold;
                        try {
                            cut = DeadArgs.neutralize(classes);
                        } catch (Throwable t) {
                            strSkip.add("dead-arg-error:" + t.getClass().getSimpleName());
                            break;
                        }
                        fold += FlowSimplifier.optimisticFoldFiltered(classes, reflOpt2);
                        for (ClassNode cn2 : classes.values())
                            for (MethodNode mm2 : cn2.methods) {
                                java.util.Map<String, FlowSimplifier.Const> cc2 =
                                        FlowSimplifier.unwrittenDefaultsFiltered(classes, reflOpt2);
                                cc2.putAll(FlowSimplifier.clinitConstants(cn2, classes));
                                Map<Integer, Object> mm2Seed = seedFor(seeds, cn2, mm2);
                                fold += FlowSimplifier.foldMethod(cn2, mm2, cc2,
                                        FlowSimplifier.trivialGetters(cn2), mm2Seed);
                                fold += Rewriter.stripNops(mm2);
                                fold += Rewriter.propagateCopies(classes, cn2, mm2);
                                fold += Rewriter.removeDeadStores(cn2, mm2);
                                Rewriter.collapseGotos(mm2);
                                dead += Rewriter.removeDeadCode(mm2);
                            }
                        dead += Rewriter.removeDeadMethods(classes);
                        dead += Rewriter.removeDeadFields(classes, regenedAll, manufactured, origFields);
                        // a quiet cut is not enough: the cleanup at the tail of a
                        // round (foldJumps, collapseGotos, dead stores) can expose
                        // work for the next round's head, so stop only when a full
                        // round changed nothing at all
                        if (cut == 0 && fold == foldBefore && dead == deadBefore) break;
                        deadBefore = dead;
                    }
                } catch (Throwable t) {
                    strSkip.add("dead-arg-cleanup-error:" + t.getClass().getSimpleName());
                }

                try {
                doRename = config.rename();
                Map<String, String> mapping = new LinkedHashMap<>();
                if (changelog != null) {
                    mapping.putAll(changelog.buildMapping(classes));
                    for (Map.Entry<String, String> se : changelog.sources.entrySet()) {
                        ClassNode cn = classes.get(se.getKey() + ".class");
                        if (cn != null && se.getValue() != null && !se.getValue().isEmpty())
                            cn.sourceFile = se.getValue();
                    }
                }
                if (doRename) {
                    // names the code's own usage implies, for members no changelog
                    // named. Before the generated fallbacks so a real suggestion
                    // occupies the slot first; the changelog went in even earlier.
                    for (Map.Entry<String, String> se
                            : SemanticRenamer.infer(classes, mapping).entrySet())
                        mapping.putIfAbsent(se.getKey(), se.getValue());
                    Map<String, String> heur = Renamer.buildMapping(classes, dyn);
                    for (Map.Entry<String, String> he : heur.entrySet())
                        mapping.putIfAbsent(he.getKey(), he.getValue());
                }
                // An explicit --map changelog applies even when heuristic renaming
                // is disabled: --no-rename turns off name *generation*, not the
                // names the user explicitly supplied.
                if (!mapping.isEmpty()) {
                    renamed = mapping.size();
                    finalClasses = Renamer.apply(classes, mapping);
                }
                } catch (Throwable t) {
                    strSkip.add("rename-error:" + t.getClass().getSimpleName());
                    doRename = false;
                    renamed = 0;
                    finalClasses = classes;
                }

                try {
                    dead += Rewriter.removeEmptyClinits(finalClasses);
                    for (ClassNode cn : finalClasses.values()) {
                        for (MethodNode m : cn.methods) {
                            dead += Rewriter.polish(m);
                        }
                    }
                } catch (Throwable t) {
                    strSkip.add("polish-error:" + t.getClass().getSimpleName());
                }
            }
        } finally {
            if (dyn != null) try { dyn.close(); } catch (Exception ignored) {}
        }
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> en : raw.entrySet()) {
            String n = en.getKey();
            if (n.endsWith(".class") && finalClasses.containsKey(n)) {
                try { out.put(n, ClassIO.toBytes(finalClasses.get(n))); }
                catch (Exception ex) { out.put(n, en.getValue()); }
            } else out.put(n, en.getValue());
        }

        Map<String, byte[]> final2 = new LinkedHashMap<>();
        if (doRename || renamed > 0) {
            for (Map.Entry<String, ClassNode> e : finalClasses.entrySet()) {
                try { final2.put(e.getKey(), ClassIO.toBytes(e.getValue())); }
                catch (Exception ex) {
                    if (config.debugWrite())
                        System.err.println("[write-error] " + e.getKey() + ": " + ex);
                    strSkip.add(e.getKey() + " write-error:" + ex.getClass().getSimpleName());
                    // Never drop a class: fall back to the already-encoded (or
                    // raw) bytes from the first pass instead of emitting a jar
                    // with a missing member of the hierarchy.
                    byte[] prev = out.get(e.getKey());
                    if (prev != null) final2.put(e.getKey(), prev);
                }
            }
            for (Map.Entry<String, byte[]> en : raw.entrySet()) {
                if (!en.getKey().endsWith(".class")) final2.put(en.getKey(), en.getValue());
            }
            out = final2;
        }
        Verifier.Result v = Verifier.Result.combine(
                Verifier.verifyClasses(out), Verifier.verifyReferences(out));
        return new Result(out, new Stats(strP, strSkip, intP, intUnres, handR, fold, dead,
                refIn, paramCalls, paramCallees, renamed, classes.size(), strSaltedGroups,
                refUnresolved, strGuessed),
                v.ok(), v.log());
    }

    /** {@code invokedynamic} sites still bootstrapped by a class of the input jar. */
    private static int unresolvedReferences(Map<String, ClassNode> classes) {
        int n = 0;
        for (ClassNode cn : classes.values()) {
            for (MethodNode m : cn.methods) {
                for (AbstractInsnNode i : m.instructions) {
                    if (i instanceof InvokeDynamicInsnNode indy
                            && classes.containsKey(indy.bsm.getOwner() + ".class")) n++;
                }
            }
        }
        return n;
    }

    /** Propagated seed values of one method, or {@code null} when unknown. */
    private static Map<Integer, Object> seedFor(Map<String, Map<Integer, Object>> seeds,
                                                ClassNode cn, MethodNode m) {
        if (seeds == null || seeds.isEmpty() || m == null) return null;
        Map<Integer, Object> s = seeds.get(cn.name + "." + m.name + m.desc);
        return s == null || s.isEmpty() ? null : s;
    }

    /** Same, keyed by {@code name + desc} so a pass can look up its own methods. */
    private static Map<String, Map<Integer, Object>> classSeeds(
            Map<String, Map<Integer, Object>> seeds, ClassNode cn) {
        if (seeds == null || seeds.isEmpty()) return null;
        Map<String, Map<Integer, Object>> o = new LinkedHashMap<>();
        for (MethodNode m : cn.methods) {
            Map<Integer, Object> s = seeds.get(cn.name + "." + m.name + m.desc);
            if (s != null && !s.isEmpty()) o.put(m.name + m.desc, s);
        }
        return o.isEmpty() ? null : o;
    }

    private static long[] keysOf(ReferenceResolver.IndySite s) {
        if (s.keys() == null || s.keys().isEmpty()) return null;
        long[] o = new long[s.keys().size()];
        for (int i = 0; i < o.length; i++) o[i] = s.keys().get(i);
        return o;
    }

}
