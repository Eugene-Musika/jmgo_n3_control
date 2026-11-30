import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

class CheckI18n {
    private static final Pattern XML_ARG = Pattern.compile("%%|%(\\d+\\$[-+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z])");
    private static final Pattern WEB_ARG = Pattern.compile("\\{\\d+\\}");
    private static final Pattern JSON_ENTRY = Pattern.compile(
            "\\s*\"([a-z][a-z0-9_]*)\"\\s*:\\s*\"((?:[^\"\\\\\\x00-\\x1f]|\\\\(?:[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}))*)\"\\s*");
    private static final Pattern JSON_ESCAPE = Pattern.compile("\\\\(?:u([0-9a-fA-F]{4})|.)");

    public static void main(String[] args) throws Exception {
        Path res = Path.of("res");
        Path web = Path.of("assets/i18n");
        Path nativeEnglish = res.resolve("values/strings.xml");
        Path webEnglish = web.resolve("en.json");
        var nativeBaseline = nativeCatalog(nativeEnglish);
        var webBaseline = webCatalog(webEnglish);
        try (var dirs = Files.list(res); var files = Files.list(web)) {
            for (var dir : dirs.filter(p -> p.getFileName().toString().startsWith("values-")).sorted().toList()) {
                var file = dir.resolve("strings.xml");
                if (Files.isRegularFile(file)) compare(file, nativeBaseline, nativeCatalog(file));
            }
            for (var file : files.filter(p -> p.toString().endsWith(".json") && !p.equals(webEnglish)).sorted().toList()) {
                compare(file, webBaseline, webCatalog(file));
            }
        }
        System.out.println("Localization keys and placeholders match the English catalogs.");
    }

    private static Map<String, Set<String>> nativeCatalog(Path path) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var strings = factory.newDocumentBuilder().parse(path.toFile()).getElementsByTagName("string");
        Map<String, Set<String>> result = new TreeMap<>();
        for (int i = 0; i < strings.getLength(); i++) {
            Element str = (Element) strings.item(i);
            Set<String> placeholders = XML_ARG.matcher(str.getTextContent()).results()
                    .map(m -> m.group(1)).filter(arg -> arg != null).collect(Collectors.toCollection(TreeSet::new));
            add(path, result, str.getAttribute("name"), placeholders);
        }
        return result;
    }

    private static Map<String, Set<String>> webCatalog(Path path) throws IOException {
        String json = Files.readString(path).strip();
        Map<String, Set<String>> result = new TreeMap<>();
        if (!json.startsWith("{") || !json.endsWith("}")) throw new IOException(path + ": expected a JSON object");
        Matcher entry = JSON_ENTRY.matcher(json);
        int pos = 1;
        if (json.substring(1, json.length() - 1).isBlank()) return result;
        while (true) {
            if (!entry.region(pos, json.length()).lookingAt()) throw new IOException(path + ": invalid catalog entry at " + pos);
            String value = JSON_ESCAPE.matcher(entry.group(2)).replaceAll(m -> Matcher.quoteReplacement(
                    m.group(1) == null ? "\u0001" : String.valueOf((char) Integer.parseInt(m.group(1), 16))));
            Set<String> placeholders = WEB_ARG.matcher(value).results()
                    .map(MatchResult::group).collect(Collectors.toCollection(TreeSet::new));
            add(path, result, entry.group(1), placeholders);
            if (entry.end() == json.length() - 1) return result;
            if (json.charAt(entry.end()) != ',') throw new IOException(path + ": expected comma at " + entry.end());
            pos = entry.end() + 1;
        }
    }

    private static void add(Path file, Map<String, Set<String>> catalog, String key, Set<String> placeholders)
            throws IOException {
        if (catalog.putIfAbsent(key, placeholders) != null) throw new IOException(file + ": duplicate key " + key);
    }

    private static void compare(Path file, Map<String, Set<String>> english, Map<String, Set<String>> catalog) {
        var missing = new TreeSet<>(english.keySet());
        missing.removeAll(catalog.keySet());
        var extra = new TreeSet<>(catalog.keySet());
        extra.removeAll(english.keySet());
        var changed = new TreeSet<>(english.keySet());
        changed.removeIf(key -> !catalog.containsKey(key) || english.get(key).equals(catalog.get(key)));
        if (!missing.isEmpty() || !extra.isEmpty() || !changed.isEmpty()) {
            throw new IllegalStateException(file + ": missing keys " + missing + ", extra keys " + extra
                    + ", mismatched placeholders " + changed);
        }
    }
}
