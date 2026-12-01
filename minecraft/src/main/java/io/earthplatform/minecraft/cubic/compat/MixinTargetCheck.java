package io.earthplatform.minecraft.cubic.compat;

import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Checks one of our mixins into another mod against the class that mod really ships, before Mixin
 * applies it. Another mod's update can move a field to a superclass, rename a method or change a
 * signature; Mixin answers each of those with an error that stops the game, even for a
 * {@code @Pseudo} mixin whose injectors all say {@code require = 0}. Whatever this finds, the
 * caller leaves the mixin out, so the player loses one compatibility fix instead of the game.
 *
 * <p>It looks for the faults that are fatal: a {@code @Shadow} member the target does not declare,
 * a required injector with nothing to inject into, a handler whose {@code static} modifier or
 * callback type cannot fit the method it changes. Anything it does not understand passes. Reads
 * class files only, so it is safe in a mixin plugin, before any Minecraft class may load.
 */
public final class MixinTargetCheck {
    private static final String SHADOW = "Lorg/spongepowered/asm/mixin/Shadow;";
    private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
    private static final String COERCE = "Lorg/spongepowered/asm/mixin/injection/Coerce;";
    private static final String CALLBACK = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";
    private static final String CALLBACK_RETURNABLE = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;";

    private MixinTargetCheck() {}

    /**
     * What stops {@code mixin} from applying to {@code target}, or null when nothing found does.
     * {@code defaultRequire} is the mixin config's {@code injectors.defaultRequire}.
     */
    public static String problem(ClassNode mixin, ClassNode target, int defaultRequire) {
        for (FieldNode field : mixin.fields) {
            AnnotationNode shadow = annotation(field.visibleAnnotations, field.invisibleAnnotations, SHADOW);
            if (shadow == null) continue;
            List<String> names = shadowNames(field.name, shadow);
            FieldNode found = null;
            for (FieldNode candidate : target.fields)
                if (names.contains(candidate.name) && candidate.desc.equals(field.desc)) found = candidate;
            if (found == null) return "it no longer has the field " + field.name + " (" + Type.getType(field.desc).getClassName() + ")";
            if (isStatic(found.access) != isStatic(field.access)) return "its field " + field.name + " changed between static and not";
        }
        for (MethodNode method : mixin.methods) {
            AnnotationNode shadow = annotation(method.visibleAnnotations, method.invisibleAnnotations, SHADOW);
            if (shadow != null) {
                List<String> names = shadowNames(method.name, shadow);
                MethodNode found = null;
                for (MethodNode candidate : target.methods)
                    if (names.contains(candidate.name) && candidate.desc.equals(method.desc)) found = candidate;
                if (found == null) return "it no longer has the method " + method.name + method.desc;
                if (isStatic(found.access) != isStatic(method.access)) return "its method " + method.name + " changed between static and not";
                continue;
            }
            String problem = injectorProblem(method, target, defaultRequire);
            if (problem != null) return problem;
        }
        return null;
    }

    private static String injectorProblem(MethodNode handler, ClassNode target, int defaultRequire) {
        List<AnnotationNode> all = new ArrayList<>();
        if (handler.visibleAnnotations != null) all.addAll(handler.visibleAnnotations);
        if (handler.invisibleAnnotations != null) all.addAll(handler.invisibleAnnotations);
        for (AnnotationNode injector : all) {
            if (!(value(injector, "method") instanceof List<?> selectors) || selectors.isEmpty()) continue;
            int require = value(injector, "require") instanceof Integer explicit && explicit >= 0 ? explicit : defaultRequire;
            List<MethodNode> matched = new ArrayList<>();
            for (Object selector : selectors) {
                if (!(selector instanceof String text)) return null;
                Selector parsed = Selector.method(text);
                if (parsed == null) return null; // a pattern this does not read: leave it to Mixin
                for (MethodNode candidate : target.methods)
                    if (parsed.matches(candidate.name, candidate.desc) && !matched.contains(candidate)) matched.add(candidate);
            }
            if (matched.isEmpty()) {
                if (require > 0) return "it no longer has the method " + selectors.get(0);
                continue;
            }
            boolean inject = INJECT.equals(injector.desc);
            int points = 0;
            for (MethodNode into : matched) {
                boolean targetStatic = isStatic(into.access), handlerStatic = isStatic(handler.access);
                if (inject) {
                    // A callback is checked against every method it names, whether or not its point is found there.
                    if (targetStatic != handlerStatic) return "its method " + into.name + " changed between static and not";
                    if (!callbackFits(handler, into)) return "its method " + into.name + " changed its parameters or return type to " + into.desc;
                }
                int here = injectionPoints(injector, into);
                if (here < 0) points = Integer.MAX_VALUE; // a kind of point this does not read: assume it is there
                else if (here > 0) {
                    if (targetStatic && !handlerStatic) return "its method " + into.name + " became static";
                    if (points != Integer.MAX_VALUE) points += here;
                }
            }
            if (points < require)
                return "its method " + matched.get(0).name + " no longer has the code " + handler.name + " changes";
        }
        return null;
    }

    /** {@code @Inject}: the target's leading parameters (any number of them, in order), then the callback of the right kind. */
    private static boolean callbackFits(MethodNode handler, MethodNode into) {
        Type[] mine = Type.getArgumentTypes(handler.desc), theirs = Type.getArgumentTypes(into.desc);
        String callback = Type.getReturnType(into.desc) == Type.VOID_TYPE ? CALLBACK : CALLBACK_RETURNABLE;
        int at = -1;
        for (int i = 0; i < mine.length && at < 0; i++) {
            String desc = mine[i].getDescriptor();
            if (desc.equals(CALLBACK) || desc.equals(CALLBACK_RETURNABLE)) at = i;
        }
        if (at < 0) return true; // not a shape this knows
        if (!mine[at].getDescriptor().equals(callback)) return false;
        if (at > theirs.length) return false;
        for (int i = 0; i < at; i++)
            if (!mine[i].equals(theirs[i]) && !coerced(handler, i)) return false;
        return true;
    }

    private static boolean coerced(MethodNode handler, int parameter) {
        return has(handler.visibleParameterAnnotations, parameter) || has(handler.invisibleParameterAnnotations, parameter);
    }

    private static boolean has(List<AnnotationNode>[] byParameter, int parameter) {
        if (byParameter == null || parameter >= byParameter.length || byParameter[parameter] == null) return false;
        for (AnnotationNode node : byParameter[parameter]) if (COERCE.equals(node.desc)) return true;
        return false;
    }

    /** How many places in {@code method} the injector's {@code at} and {@code constant} points name, or -1 for a kind of point this does not read. */
    private static int injectionPoints(AnnotationNode injector, MethodNode method) {
        List<AnnotationNode> ats = nodes(value(injector, "at")), constants = nodes(value(injector, "constant"));
        if (value(injector, "slice") != null || (ats.isEmpty() && constants.isEmpty())) return -1;
        int count = 0;
        for (AnnotationNode at : ats) {
            String kind = value(at, "value") instanceof String text ? text : "";
            String where = value(at, "target") instanceof String text ? text.replace(" ", "") : "";
            boolean invoke = kind.equals("INVOKE") || kind.equals("INVOKE_ASSIGN"), field = kind.equals("FIELD"), fresh = kind.equals("NEW");
            if (where.isEmpty() || !(invoke || field || fresh)) return -1;
            Selector selector = fresh ? null : Selector.member(where);
            if (!fresh && selector == null) return -1;
            String created = fresh ? createdType(where) : null;
            for (AbstractInsnNode insn : method.instructions) {
                if (invoke && insn instanceof MethodInsnNode call && selector.matches(call.owner, call.name, call.desc)) count++;
                else if (field && insn instanceof FieldInsnNode access && selector.matches(access.owner, access.name, access.desc)) count++;
                else if (fresh && insn.getOpcode() == Opcodes.NEW && ((TypeInsnNode) insn).desc.equals(created)) count++;
            }
        }
        for (AnnotationNode constant : constants) {
            Object wanted = null;
            for (String key : List.of("intValue", "floatValue", "longValue", "doubleValue", "stringValue"))
                if (value(constant, key) != null) wanted = value(constant, key);
            if (wanted == null || (wanted instanceof Integer zero && zero == 0)) return -1; // null, class, or a zero hidden in a comparison
            for (AbstractInsnNode insn : method.instructions)
                if (wanted.equals(constantOf(insn))) count++;
        }
        return count;
    }

    private static String createdType(String target) {
        String type = target.startsWith("(") ? target.substring(target.indexOf(')') + 1) : target;
        if (type.startsWith("L") && type.endsWith(";")) type = type.substring(1, type.length() - 1);
        return type.replace('.', '/');
    }

    private static Object constantOf(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        if (insn instanceof LdcInsnNode ldc) return ldc.cst;
        if (insn instanceof IntInsnNode push && (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH)) return push.operand;
        if (op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5) return op - Opcodes.ICONST_0;
        if (op == Opcodes.LCONST_0 || op == Opcodes.LCONST_1) return (long) (op - Opcodes.LCONST_0);
        if (op >= Opcodes.FCONST_0 && op <= Opcodes.FCONST_2) return (float) (op - Opcodes.FCONST_0);
        if (op == Opcodes.DCONST_0 || op == Opcodes.DCONST_1) return (double) (op - Opcodes.DCONST_0);
        return null;
    }

    private static List<String> shadowNames(String name, AnnotationNode shadow) {
        List<String> names = new ArrayList<>();
        String prefix = value(shadow, "prefix") instanceof String text ? text : "shadow$";
        names.add(name.startsWith(prefix) ? name.substring(prefix.length()) : name);
        if (value(shadow, "aliases") instanceof List<?> aliases) for (Object alias : aliases) names.add(String.valueOf(alias));
        return names;
    }

    private static boolean isStatic(int access) { return (access & Opcodes.ACC_STATIC) != 0; }

    @SafeVarargs
    private static AnnotationNode annotation(List<AnnotationNode> visible, List<AnnotationNode> invisible, String... descs) {
        for (List<AnnotationNode> list : new ArrayList<>(java.util.Arrays.asList(visible, invisible)))
            if (list != null) for (AnnotationNode node : list) for (String desc : descs) if (desc.equals(node.desc)) return node;
        return null;
    }

    private static Object value(AnnotationNode node, String key) {
        if (node.values == null) return null;
        for (int i = 0; i + 1 < node.values.size(); i += 2) if (key.equals(node.values.get(i))) return node.values.get(i + 1);
        return null;
    }

    private static List<AnnotationNode> nodes(Object value) {
        List<AnnotationNode> result = new ArrayList<>();
        if (value instanceof AnnotationNode node) result.add(node);
        else if (value instanceof List<?> list) for (Object each : list) if (each instanceof AnnotationNode node) result.add(node);
        return result;
    }

    /** A method or field named the way mixin annotations name them: {@code Lowner;name(args)ret}, {@code name}, {@code name*}. */
    private record Selector(String owner, String name, boolean prefix, String desc) {
        /** A {@code method =} entry, or null for the forms this does not read (patterns, quantifiers). */
        static Selector method(String text) {
            String s = text.replace(" ", "");
            if (s.isEmpty() || s.startsWith("@") || s.startsWith("/") || s.contains("{") || s.endsWith("+")) return null;
            Selector member = member(s);
            return member == null || member.desc != null && !member.desc.startsWith("(") ? null : member;
        }

        /** An {@code @At} target for a call or a field access. */
        static Selector member(String s) {
            String owner = null, rest = s;
            int paren = s.indexOf('('), semi = s.indexOf(';');
            if (s.startsWith("L") && semi > 0 && (paren < 0 || semi < paren)) {
                owner = s.substring(1, semi);
                rest = s.substring(semi + 1);
            } else {
                int end = paren >= 0 ? paren : s.indexOf(':') >= 0 ? s.indexOf(':') : s.length();
                int dot = Math.max(s.lastIndexOf('.', end), s.lastIndexOf("::", end) >= 0 ? s.lastIndexOf("::", end) + 1 : -1);
                if (dot >= 0) {
                    if (s.charAt(dot) == '.' && !s.contains("/")) owner = s.substring(0, dot).replace('.', '/');
                    rest = s.substring(dot + 1);
                }
            }
            if (rest.startsWith("::")) rest = rest.substring(2);
            String name = rest, desc = null;
            int open = rest.indexOf('('), colon = rest.indexOf(':');
            if (open >= 0) {
                name = rest.substring(0, open);
                desc = rest.substring(open);
            } else if (colon >= 0) {
                name = rest.substring(0, colon);
                desc = rest.substring(colon + 1);
            }
            boolean prefix = name.endsWith("*");
            if (prefix) name = name.substring(0, name.length() - 1);
            if (name.contains("*") || name.contains("[")) return null;
            return new Selector(owner, name, prefix, desc);
        }

        boolean matches(String candidate, String candidateDesc) {
            boolean named = prefix ? candidate.startsWith(name) : name.isEmpty() || candidate.equals(name);
            return named && (desc == null || desc.equals(candidateDesc));
        }

        boolean matches(String candidateOwner, String candidate, String candidateDesc) {
            return (owner == null || owner.equals(candidateOwner)) && matches(candidate, candidateDesc);
        }
    }
}
