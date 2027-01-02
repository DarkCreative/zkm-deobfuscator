package com.zkmdeobf;

import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Static-mode source of decrypted values: runs the input's own {@code <clinit>}
 * and decryptor methods in {@link MiniInterpreter}, with no class loader, so
 * nothing from the jar is loaded or executed on the host JVM.
 *
 * <p>Every method answers {@code null} when the interpreter cannot follow the
 * code. Callers must then leave the site untouched; guessing table boundaries
 * or picking the most readable candidate produces jars that verify but print
 * the wrong strings.</p>
 */
final class StaticEmulator {

    /** Untouched copy of the input classes; the pipeline rewrites its own. */
    private final Map<String, ClassNode> pristine;

    /** Static state after {@code <clinit>}, per class; {@code null} value = cannot emulate. */
    private final Map<String, Map<String, Object>> states = new HashMap<>();

    StaticEmulator(Map<String, ClassNode> pristine) {
        this.pristine = pristine;
    }

    /** Result of calling a static method of {@code owner}, or {@code null} if unknown. */
    Object invoke(String owner, String name, String desc, Object... args) {
        ClassNode cn = pristine.get(owner + ".class");
        Map<String, Object> state = state(owner);
        if (cn == null || state == null) return null;
        MethodNode m = ClassIO.findMethod(cn, name, desc);
        if (m == null) return null;
        try {
            MiniInterpreter.Ctx ctx = new MiniInterpreter.Ctx(
                    pristine, null, 0, new HashSet<>(), new HashMap<>(state));
            return MiniInterpreter.run(ctx, cn, m, args);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Value of a static {@code String} field after class initialization. */
    String string(String owner, String field) {
        Map<String, Object> state = state(owner);
        if (state == null) return null;
        return state.get(owner + "." + field) instanceof String s ? s : null;
    }

    /** Contents of a static {@code String[]} field after class initialization. */
    List<String> table(String owner, String field) {
        Map<String, Object> state = state(owner);
        if (state == null) return null;
        return strings(state.get(owner + "." + field));
    }

    /**
     * The one fully populated {@code String[]} of a class, for decryptors whose
     * table field is not named at the call site. Ambiguity answers {@code null}.
     */
    List<String> onlyEncryptedTable(ClassNode cn) {
        MethodNode clinit = ClassIO.findMethod(cn, "<clinit>", "()V");
        if (clinit == null) return null;
        List<Integer> sizes = StringDecryptor.tableSizes(clinit);
        List<String> found = null;
        for (var f : cn.fields) {
            if (!f.desc.equals("[Ljava/lang/String;")) continue;
            List<String> t = table(cn.name, f.name);
            if (t == null || t.contains(null) || !sizes.contains(t.size())) continue;
            if (found != null && !found.equals(t)) return null;
            found = t;
        }
        return found;
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof MiniInterpreter.Arr a) || !(a.data instanceof Object[] o)) return null;
        String[] out = new String[o.length];
        for (int i = 0; i < o.length; i++) {
            if (o[i] instanceof String s) out[i] = s;
            else if (o[i] != null && o[i] != MiniInterpreter.NULL) return null;
        }
        return Arrays.asList(out);
    }

    private Map<String, Object> state(String owner) {
        if (!states.containsKey(owner)) {
            ClassNode cn = pristine.get(owner + ".class");
            Map<String, Object> s = null;
            if (cn != null) {
                try {
                    s = MiniInterpreter.emulateClinit(pristine, null, cn);
                } catch (RuntimeException e) {
                    s = null;
                }
            }
            states.put(owner, s);
        }
        return states.get(owner);
    }
}
