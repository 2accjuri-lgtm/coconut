import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Prueft die kompilierten Mixins einer 26.x-Fassung gegen das echte Minecraft-Jar - ohne Spielstart.
 * Ohne Remap (26.x) prueft sonst niemand die Mixin-Strings; falsche Ziele fielen erst beim Laden auf.
 *
 * Geprueft wird: jede Mixin-Klasse steht in coconut.mixins.json (und umgekehrt), Zielklassen existieren,
 * method-Selektoren treffen eine Methode der Zielklasse, INVOKE/FIELD/NEW-Ziele stehen wirklich im
 * Bytecode der getroffenen Methode, @Shadow/@Accessor/@Invoker/@Overwrite-Ziele existieren und
 * {@code @Local(name = ...)} gibt es als lokale Variable.
 *
 * Aufruf: MixinCheck <classes-Ordner> <coconut.mixins.json> <Klassenpfad (; getrennt) oder @Datei>
 */
public class MixinCheck {
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/";
    private static final Set<String> INJECTORS = Set.of(
        MIXIN + "injection/Inject;", MIXIN + "injection/Redirect;", MIXIN + "injection/ModifyArg;",
        MIXIN + "injection/ModifyArgs;", MIXIN + "injection/ModifyVariable;", MIXIN + "injection/ModifyConstant;",
        "Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;",
        "Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;",
        "Lcom/llamalad7/mixinextras/injector/ModifyReceiver;",
        "Lcom/llamalad7/mixinextras/injector/WrapWithCondition;",
        "Lcom/llamalad7/mixinextras/injector/v2/WrapWithCondition;",
        "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;",
        "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;");
    private static final String LOCAL = "Lcom/llamalad7/mixinextras/sugar/Local;";

    private final Map<String, Path> library = new HashMap<>();
    private final Map<String, ClassNode> cache = new HashMap<>();
    private final List<String> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private int injections;

    public static void main(String[] args) throws IOException {
        if (args.length < 3) {
            System.err.println("Aufruf: MixinCheck <classes-Ordner> <coconut.mixins.json> <Klassenpfad>");
            System.exit(2);
        }
        new MixinCheck().run(Path.of(args[0]), Path.of(args[1]), args[2]);
    }

    private void run(Path classes, Path config, String classpath) throws IOException {
        if (classpath.startsWith("@")) classpath = Files.readString(Path.of(classpath.substring(1))).trim();
        for (String entry : classpath.split(java.io.File.pathSeparator)) {
            if (entry.endsWith(".jar") && Files.isRegularFile(Path.of(entry))) indexJar(Path.of(entry));
        }
        String json = Files.readString(config);
        Matcher pm = Pattern.compile("\"package\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        if (!pm.find()) throw new IOException("package fehlt in " + config);
        String pkg = pm.group(1).replace('.', '/');
        Set<String> listed = new LinkedHashSet<>();
        Matcher lm = Pattern.compile("\"(client|mixins|server)\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(json);
        while (lm.find()) {
            Matcher em = Pattern.compile("\"([^\"]+)\"").matcher(lm.group(2));
            while (em.find()) listed.add(pkg + "/" + em.group(1).replace('.', '/'));
        }

        Path mixinDir = classes.resolve(pkg);
        Set<String> found = new LinkedHashSet<>();
        if (Files.isDirectory(mixinDir)) {
            try (Stream<Path> s = Files.walk(mixinDir)) {
                for (Path p : (Iterable<Path>) s.filter(x -> x.toString().endsWith(".class"))::iterator) {
                    ClassNode cn = read(Files.newInputStream(p));
                    if (annotation(cn.visibleAnnotations, cn.invisibleAnnotations, MIXIN + "Mixin;") != null) {
                        found.add(cn.name);
                        if (!listed.contains(cn.name)) error(cn.name, "steht nicht in " + config.getFileName());
                        checkMixin(cn);
                    }
                }
            }
        }
        for (String name : listed) {
            if (!found.contains(name)) error(name, "steht in " + config.getFileName() + ", aber es gibt keine Mixin-Klasse");
        }

        warnings.forEach(w -> System.out.println("Warnung: " + w));
        errors.forEach(e -> System.out.println("FEHLER: " + e));
        System.out.printf("MixinCheck: %d Mixins, %d Injektionen geprueft - %d Fehler, %d Warnungen%n",
            found.size(), injections, errors.size(), warnings.size());
        if (!errors.isEmpty()) System.exit(1);
    }

    // ------------------------------------------------------------------ ein Mixin

    private void checkMixin(ClassNode mixin) {
        AnnotationNode an = annotation(mixin.visibleAnnotations, mixin.invisibleAnnotations, MIXIN + "Mixin;");
        List<ClassNode> targets = new ArrayList<>();
        for (Object t : list(value(an, "value"))) targets.add(target(mixin, ((Type) t).getInternalName()));
        for (Object t : list(value(an, "targets"))) targets.add(target(mixin, ((String) t).replace('.', '/')));
        targets.removeIf(t -> t == null);
        if (targets.isEmpty()) return;

        for (FieldNode f : mixin.fields) {
            if (annotation(f.visibleAnnotations, f.invisibleAnnotations, MIXIN + "Shadow;") == null) continue;
            String name = f.name.startsWith("shadow$") ? f.name.substring(7) : f.name;
            for (ClassNode t : targets) {
                if (findField(t, name, false) == null) {
                    if (findField(t, name, true) != null) warn(mixin.name, "@Shadow-Feld " + name + " liegt nur in einer Oberklasse von " + t.name);
                    else error(mixin.name, "@Shadow-Feld " + name + " fehlt in " + t.name);
                }
            }
        }

        for (MethodNode m : mixin.methods) {
            String where = mixin.name + "." + m.name;
            if (annotation(m.visibleAnnotations, m.invisibleAnnotations, MIXIN + "Shadow;") != null
                || annotation(m.visibleAnnotations, m.invisibleAnnotations, MIXIN + "Overwrite;") != null) {
                String name = m.name.startsWith("shadow$") ? m.name.substring(7) : m.name;
                for (ClassNode t : targets) {
                    if (findMethod(t, name, m.desc, false) == null) {
                        if (findMethod(t, name, m.desc, true) != null) warn(where, "Methode " + name + m.desc + " liegt nur in einer Oberklasse von " + t.name);
                        else error(where, "@Shadow/@Overwrite-Methode " + name + m.desc + " fehlt in " + t.name);
                    }
                }
                continue;
            }
            AnnotationNode acc = annotation(m.visibleAnnotations, m.invisibleAnnotations, MIXIN + "gen/Accessor;");
            if (acc != null) {
                String name = (String) value(acc, "value");
                if (name == null || name.isEmpty()) name = decap(m.name.replaceFirst("^(get|is|set)", ""));
                for (ClassNode t : targets) {
                    if (findField(t, name, false) == null) error(where, "@Accessor-Feld " + name + " fehlt in " + t.name);
                }
                continue;
            }
            AnnotationNode inv = annotation(m.visibleAnnotations, m.invisibleAnnotations, MIXIN + "gen/Invoker;");
            if (inv != null) {
                String name = (String) value(inv, "value");
                if (name == null || name.isEmpty()) name = decap(m.name.replaceFirst("^(call|invoke|new|create)", ""));
                for (ClassNode t : targets) {
                    boolean ok = name.equals("<init>") || findMethod(t, name, m.desc, false) != null
                        || findByName(t, name).stream().anyMatch(x -> sameArgs(x.desc, m.desc));
                    if (!ok) error(where, "@Invoker-Methode " + name + m.desc + " fehlt in " + t.name);
                }
                continue;
            }
            for (AnnotationNode a : all(m.visibleAnnotations, m.invisibleAnnotations)) {
                if (!INJECTORS.contains(a.desc)) continue;
                injections++;
                for (ClassNode t : targets) checkInjector(where, m, a, t);
            }
        }
    }

    private void checkInjector(String where, MethodNode handler, AnnotationNode inj, ClassNode target) {
        List<MethodNode> hit = new ArrayList<>();
        for (Object o : list(value(inj, "method"))) {
            String sel = (String) o;
            List<MethodNode> m = select(target, sel);
            if (m.isEmpty()) error(where, "method = \"" + sel + "\" trifft nichts in " + target.name);
            hit.addAll(m);
        }
        if (hit.isEmpty()) return;

        List<AnnotationNode> ats = new ArrayList<>();
        for (Object o : list(value(inj, "at"))) ats.add((AnnotationNode) o);
        for (Object s : list(value(inj, "slice"))) {
            AnnotationNode slice = (AnnotationNode) s;
            if (value(slice, "from") instanceof AnnotationNode f) ats.add(f);
            if (value(slice, "to") instanceof AnnotationNode t) ats.add(t);
        }
        for (AnnotationNode at : ats) {
            String kind = (String) value(at, "value");
            String tgt = (String) value(at, "target");
            if (kind == null || tgt == null || tgt.isEmpty()) continue;
            boolean ok = switch (kind) {
                case "INVOKE", "INVOKE_ASSIGN", "INVOKE_STRING" -> hit.stream().anyMatch(mn -> hasInvoke(mn, tgt));
                case "FIELD" -> hit.stream().anyMatch(mn -> hasField(mn, tgt));
                case "NEW" -> hit.stream().anyMatch(mn -> hasNew(mn, tgt));
                default -> true;
            };
            if (!ok) error(where, "@At(" + kind + ") \"" + tgt + "\" steht nicht im Bytecode von "
                + target.name + "." + hit.get(0).name);
        }

        List<AnnotationNode>[] params = handler.invisibleParameterAnnotations != null
            ? handler.invisibleParameterAnnotations : handler.visibleParameterAnnotations;
        if (params == null) return;
        for (List<AnnotationNode> pa : params) {
            if (pa == null) continue;
            for (AnnotationNode a : pa) {
                if (!LOCAL.equals(a.desc)) continue;
                for (Object n : list(value(a, "name"))) {
                    boolean has = hit.stream().anyMatch(mn -> mn.localVariables != null
                        && mn.localVariables.stream().anyMatch((LocalVariableNode l) -> l.name.equals(n)));
                    if (!has) error(where, "@Local(name = \"" + n + "\") gibt es nicht in " + target.name + "." + hit.get(0).name);
                }
            }
        }
    }

    // ------------------------------------------------------------------ Suche

    private static final Pattern MEMBER = Pattern.compile("^(?:L([^;]+);)?([^(:]+)(\\(.*|:.*)?$");

    private List<MethodNode> select(ClassNode t, String sel) {
        if (sel.equals("*")) return new ArrayList<>(t.methods);
        Matcher m = MEMBER.matcher(sel);
        if (!m.matches()) return List.of();
        String name = m.group(2), desc = m.group(3);
        List<MethodNode> out = new ArrayList<>();
        for (MethodNode mn : t.methods) {
            if (!mn.name.equals(name)) continue;
            if (desc == null || desc.equals(mn.desc)) out.add(mn);
        }
        return out;
    }

    private static boolean hasInvoke(MethodNode mn, String target) {
        Matcher m = MEMBER.matcher(target);
        if (!m.matches()) return false;
        for (AbstractInsnNode i : mn.instructions) {
            if (i instanceof MethodInsnNode mi && mi.name.equals(m.group(2))
                && (m.group(1) == null || mi.owner.equals(m.group(1)))
                && (m.group(3) == null || mi.desc.equals(m.group(3)))) return true;
        }
        return false;
    }

    private static boolean hasField(MethodNode mn, String target) {
        Matcher m = MEMBER.matcher(target);
        if (!m.matches()) return false;
        String desc = m.group(3) == null ? null : m.group(3).substring(1);
        for (AbstractInsnNode i : mn.instructions) {
            if (i instanceof FieldInsnNode fi && fi.name.equals(m.group(2))
                && (m.group(1) == null || fi.owner.equals(m.group(1)))
                && (desc == null || fi.desc.equals(desc))) return true;
        }
        return false;
    }

    private static boolean hasNew(MethodNode mn, String target) {
        String type = target.startsWith("L") && target.contains(";") ? target.substring(1, target.indexOf(';')) : target;
        type = type.replace('.', '/');
        for (AbstractInsnNode i : mn.instructions) {
            if (i instanceof TypeInsnNode ti && ti.getOpcode() == org.objectweb.asm.Opcodes.NEW && ti.desc.equals(type)) return true;
        }
        return false;
    }

    private FieldNode findField(ClassNode t, String name, boolean supers) {
        for (ClassNode c = t; c != null; c = supers && c.superName != null ? lookup(c.superName) : null) {
            for (FieldNode f : c.fields) if (f.name.equals(name)) return f;
            if (!supers) break;
        }
        return null;
    }

    private MethodNode findMethod(ClassNode t, String name, String desc, boolean supers) {
        for (ClassNode c = t; c != null; c = supers && c.superName != null ? lookup(c.superName) : null) {
            for (MethodNode m : c.methods) if (m.name.equals(name) && m.desc.equals(desc)) return m;
            if (!supers) break;
        }
        return null;
    }

    private static List<MethodNode> findByName(ClassNode t, String name) {
        return t.methods.stream().filter(m -> m.name.equals(name)).toList();
    }

    private static boolean sameArgs(String a, String b) {
        return a.substring(0, a.indexOf(')')).equals(b.substring(0, b.indexOf(')')));
    }

    private ClassNode target(ClassNode mixin, String name) {
        ClassNode t = lookup(name);
        if (t == null) error(mixin.name, "Zielklasse " + name + " gibt es nicht");
        return t;
    }

    // ------------------------------------------------------------------ Klassen laden

    private void indexJar(Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            zip.stream().map(ZipEntry::getName).filter(n -> n.endsWith(".class"))
                .forEach(n -> library.putIfAbsent(n.substring(0, n.length() - 6), jar));
        }
    }

    private ClassNode lookup(String name) {
        if (cache.containsKey(name)) return cache.get(name);
        ClassNode cn = null;
        Path jar = library.get(name);
        if (jar != null) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                cn = read(zip.getInputStream(zip.getEntry(name + ".class")));
            } catch (IOException e) {
                warn(name, "nicht lesbar: " + e.getMessage());
            }
        }
        cache.put(name, cn);
        return cn;
    }

    private static ClassNode read(InputStream in) {
        try (in) {
            ClassNode cn = new ClassNode();
            new ClassReader(in).accept(cn, ClassReader.SKIP_FRAMES);
            return cn;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    // ------------------------------------------------------------------ Annotationen

    @SafeVarargs
    private static List<AnnotationNode> all(List<AnnotationNode>... lists) {
        List<AnnotationNode> out = new ArrayList<>();
        for (List<AnnotationNode> l : lists) if (l != null) out.addAll(l);
        return out;
    }

    private static AnnotationNode annotation(List<AnnotationNode> a, List<AnnotationNode> b, String desc) {
        for (AnnotationNode n : all(a, b)) if (n.desc.equals(desc)) return n;
        return null;
    }

    private static Object value(AnnotationNode a, String key) {
        if (a == null || a.values == null) return null;
        for (int i = 0; i + 1 < a.values.size(); i += 2) if (key.equals(a.values.get(i))) return a.values.get(i + 1);
        return null;
    }

    private static List<?> list(Object v) {
        if (v == null) return List.of();
        return v instanceof List<?> l ? l : List.of(v);
    }

    private static String decap(String s) {
        if (s.isEmpty()) return s;
        if (s.length() > 1 && Character.isUpperCase(s.charAt(1)) && Character.isUpperCase(s.charAt(0))) return s;
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    private void error(String where, String msg) {
        errors.add(where.replace('/', '.') + ": " + msg);
    }

    private void warn(String where, String msg) {
        warnings.add(where.replace('/', '.') + ": " + msg);
    }
}
