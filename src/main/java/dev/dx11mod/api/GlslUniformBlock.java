package dev.dx11mod.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class GlslUniformBlock {
    public static final String NAME = "iris_Uniforms";

    public record Uniform(String type, String name, int arraySize, String initializer) {}

    public record Result(String vertex, String fragment, List<Uniform> uniforms) {}

    private static final Pattern UNIFORM = Pattern.compile("\\buniform\\b");
    private static final Pattern OPAQUE = Pattern.compile("^(?:[iu]?sampler\\w*|[iu]?image\\w*|atomic_uint)$");
    private static final Pattern PRECISION = Pattern.compile("^(?:highp|mediump|lowp)$");
    private static final Pattern DECLARATOR = Pattern.compile("^\\s*([A-Za-z_]\\w*)\\s*(?:\\[\\s*(\\d+)\\s*\\])?\\s*(?:=\\s*(.+))?$", Pattern.DOTALL);
    private static final Pattern STRUCT = Pattern.compile("\\bstruct\\s+([A-Za-z_]\\w*)");
    private static final Pattern BUILTIN_TYPE = Pattern.compile("^(?:bool|int|uint|float|double|[biud]?vec[234]|d?mat[234](?:x[234])?)$");

    private GlslUniformBlock() {}

    private record Declaration(int start, int end, String type, List<Uniform> uniforms) {}

    public static Result gather(String vertex, String fragment) {
        List<Declaration> vs = declarations(vertex), fs = declarations(fragment);
        Map<String, Uniform> union = new LinkedHashMap<>();
        for (List<Declaration> stage : List.of(vs, fs)) {
            for (Declaration d : stage) {
                for (Uniform u : d.uniforms) {
                    Uniform previous = union.putIfAbsent(u.name, u);
                    if (previous != null && previous.initializer == null && u.initializer != null
                            && previous.type.equals(u.type) && previous.arraySize == u.arraySize) {
                        union.put(u.name, u);
                    }
                }
            }
        }
        List<Uniform> uniforms = new ArrayList<>(union.values());
        if (uniforms.isEmpty()) return new Result(vertex, fragment, uniforms);
        return new Result(rewrite(vertex, vs, uniforms), rewrite(fragment, fs, uniforms), uniforms);
    }

    private static String rewrite(String source, List<Declaration> declarations, List<Uniform> uniforms) {
        StringBuilder block = new StringBuilder("layout(std140) uniform ").append(NAME).append(" {\n");
        for (Uniform u : uniforms) {
            block.append("    ").append(u.type).append(' ').append(u.name);
            if (u.arraySize > 0) block.append('[').append(u.arraySize).append(']');
            block.append(";\n");
        }
        block.append("};\n");
        int insertAt = declarations.isEmpty() ? afterHeader(source) : declarations.get(0).start;
        for (Uniform u : uniforms) {
            if (BUILTIN_TYPE.matcher(u.type).matches()) continue;
            Matcher struct = STRUCT.matcher(source);
            while (struct.find()) {
                if (!struct.group(1).equals(u.type)) continue;
                int end = source.indexOf("};", struct.end());
                if (end >= 0) insertAt = Math.max(insertAt, end + 2);
            }
        }
        StringBuilder out = new StringBuilder();
        int index = 0;
        boolean inserted = false;
        for (Declaration d : declarations) {
            if (!inserted && insertAt <= d.start) {
                out.append(source, index, insertAt).append(block);
                index = insertAt;
                inserted = true;
            }
            out.append(source, index, d.start);
            String removed = source.substring(d.start, d.end);
            out.append(removed.replaceAll("[^\\n]", ""));
            index = d.end;
        }
        if (!inserted) {
            out.append(source, index, Math.max(index, insertAt)).append(block);
            index = Math.max(index, insertAt);
        }
        out.append(source.substring(index));
        return out.toString();
    }

    private static int afterHeader(String source) {
        Matcher version = Pattern.compile("(?m)^\\s*#\\s*version[^\\n]*\\n").matcher(source);
        int at = version.find() ? version.end() : 0;
        Matcher extension = Pattern.compile("(?m)^\\s*#\\s*extension[^\\n]*\\n").matcher(source);
        while (extension.find(at) && extension.start() == at) at = extension.end();
        return at;
    }

    private static List<Declaration> declarations(String source) {
        List<Declaration> out = new ArrayList<>();
        int depth = 0;
        Matcher uniform = UNIFORM.matcher(source);
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') depth--;
            else if (depth == 0 && c == 'u' && uniform.find(i) && uniform.start() == i) {
                int start = lineStart(source, i);
                int semicolon = source.indexOf(';', i);
                int brace = source.indexOf('{', i);
                if (semicolon < 0) break;
                if (brace >= 0 && brace < semicolon) { i = brace; continue; }
                Declaration d = parse(source.substring(start, semicolon), start, semicolon + 1);
                if (d != null) out.add(d);
                i = semicolon + 1;
                continue;
            }
            i++;
        }
        return out;
    }

    private static int lineStart(String source, int index) {
        int s = source.lastIndexOf('\n', index - 1) + 1;
        String prefix = source.substring(s, index).trim();
        return prefix.isEmpty() || prefix.startsWith("layout") ? s : index;
    }

    private static Declaration parse(String text, int start, int end) {
        String body = text.substring(text.indexOf("uniform") + "uniform".length()).trim();
        String[] words = body.split("\\s+", 3);
        int w = 0;
        while (w < words.length && PRECISION.matcher(words[w]).matches()) w++;
        if (w >= words.length) return null;
        String type = words[w];
        if (OPAQUE.matcher(type).matches() || type.contains("[")) return null;
        String rest = body.substring(body.indexOf(type) + type.length());
        List<Uniform> uniforms = new ArrayList<>();
        for (String declarator : splitTopLevel(rest)) {
            Matcher m = DECLARATOR.matcher(declarator);
            if (!m.matches()) return null;
            uniforms.add(new Uniform(type, m.group(1), m.group(2) != null ? Integer.parseInt(m.group(2)) : 0,
                    m.group(3) != null ? m.group(3).trim() : null));
        }
        return uniforms.isEmpty() ? null : new Declaration(start, end, type, uniforms);
    }

    private static List<String> splitTopLevel(String text) {
        List<String> parts = new ArrayList<>();
        int depth = 0, from = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth--;
            else if (c == ',' && depth == 0) {
                parts.add(text.substring(from, i));
                from = i + 1;
            }
        }
        if (!text.substring(from).isBlank()) parts.add(text.substring(from));
        return parts;
    }
}
