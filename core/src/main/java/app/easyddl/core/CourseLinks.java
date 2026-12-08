package app.easyddl.core;

import java.net.URI;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

public final class CourseLinks {
    public static final String CHAOXING = "https://i.chaoxing.com/";
    public static final String UCAS = "https://sep.ucas.ac.cn/d_index/Z2tkenhfbG9jYWw=/";
    public static final String UCAS_CATALOG = "https://mooc.ucas.edu.cn/courselist/mycourse";
    private static final String UCAS_COURSES = "mooc.ucas.edu.cn";
    private static final String UCAS_PASSPORT = "passport.mooc.ucas.edu.cn";
    private static final String UCAS_LEGACY = "ecourse.ucas.ac.cn";

    public static final List<Provider> ACTIVE_PROVIDERS = List.of(Provider.UCAS);

    public enum Provider {
        CHAOXING("学习通", CourseLinks.CHAOXING, CourseLinks.CHAOXING),
        UCAS("国科大在线", CourseLinks.UCAS, UCAS_CATALOG);

        public final String label;
        public final String login;
        public final String catalog;

        Provider(String label, String login, String catalog) {
            this.label = label;
            this.login = login;
            this.catalog = catalog;
        }

        public boolean active() { return ACTIVE_PROVIDERS.contains(this); }

        public boolean accepts(String address) {
            URI url = https(address);
            if (url == null || !coursePage(address)) return false;
            String host = url.getHost().toLowerCase(Locale.ROOT);
            boolean campus = sepHost(host) || host.endsWith(".ucas.edu.cn");
            return (this == UCAS) == campus;
        }
    }

    private CourseLinks() {}

    public static boolean coursePage(String address) {
        URI url = https(address);
        if (url == null) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return host.equals("chaoxing.com") || host.endsWith(".chaoxing.com") || host.equals(UCAS_COURSES)
                || host.equals("mooc.mooc.ucas.edu.cn") || host.equals(UCAS_PASSPORT) || sepHost(host);
    }

    public static boolean authenticationPage(String address) {
        URI url = https(address);
        if (url == null || !coursePage(address)) return false;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        String path = url.getPath().toLowerCase(Locale.ROOT);
        return sepHost(host) || host.matches("^(?:passport[0-9]*|sso|cas)\\..*")
                || path.matches(".*(?:login|signin|passport|captcha).*");
    }

    public static boolean campusPortal(String address) {
        URI uri = https(address);
        return uri != null && sepHost(uri.getHost().toLowerCase(Locale.ROOT));
    }

    public static String campusHandoff(String current, String address) {
        if (!campusPortal(current)) return null;
        String target = secureCourseTarget(address);
        return Provider.UCAS.accepts(target) && !campusPortal(target) ? target : null;
    }

    private static boolean sepHost(String host) {
        return host.equals("sep.ucas.ac.cn") || host.equals("sep.ucas.edu.cn");
    }

    public static boolean studyPage(String address) {
        return coursePage(address) && !authenticationPage(address);
    }

    public static boolean assignmentList(String address) {
        URI url = https(address);
        return url != null && studyPage(address) && url.getPath().toLowerCase(Locale.ROOT)
                .matches(".*?/(?:work|homework)/(?:studentworklist|worklist|work-list|getworklist|listwork|list)(?:[./].*)?");
    }

    public static boolean sameAssignmentList(String reference, String observed) {
        if (!assignmentList(reference) || !assignmentList(observed)) return false;
        var left = URI.create(reference);
        var right = URI.create(observed);
        return left.getHost().equalsIgnoreCase(right.getHost()) && left.getRawPath().equals(right.getRawPath());
    }

    public static boolean catalogPage(String address) {
        URI url = https(address);
        return url != null && studyPage(address) && url.getPath().toLowerCase(Locale.ROOT)
                .matches(".*/courselist/(?:mycourse|courselist)(?:[./].*)?");
    }

    public static boolean ucasCourseHome(String address) {
        URI url = https(address);
        return url != null && UCAS_COURSES.equalsIgnoreCase(url.getHost()) && url.getPath().matches("/portal/?");
    }

    public static String secureCourseTarget(String address) {
        if (coursePage(address)) return address;
        if (address == null || address.length() > 4096) return null;
        URI uri;
        try { uri = URI.create(address); }
        catch (IllegalArgumentException invalid) { return null; }
        boolean http = "http".equalsIgnoreCase(uri.getScheme());
        boolean https = "https".equalsIgnoreCase(uri.getScheme());
        if ((!http && !https) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getPort() != -1 && uri.getPort() != (http ? 80 : 443)) return null;
        String host = uri.getHost().equalsIgnoreCase(UCAS_LEGACY) ? UCAS_COURSES : uri.getHost();
        String secure = "https://" + host + uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
                + (uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment());
        return coursePage(secure) ? secure : null;
    }

    public static String assignmentKey(String address) {
        URI url = https(address);
        if (url == null || !coursePage(address) || url.getRawQuery() == null
                || !url.getPath().toLowerCase(Locale.ROOT).matches(".*?/(?:work|homework)/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)/?")) return null;
        String host = url.getHost().toLowerCase(Locale.ROOT);
        var values = new ArrayList<String>();
        var identifiers = new HashMap<String, String>();
        boolean identified = false;
        for (String field : url.getRawQuery().split("&")) {
            int separator = field.indexOf('=');
            if (separator == -1) continue;
            String name = field.substring(0, separator).toLowerCase(Locale.ROOT);
            String value = field.substring(separator + 1);
            if (name.matches("workid|answerid|workanswerid|workrelationid|homeworkid")) identified = true;
            else if (!name.matches("courseid|clazzid|classid")) continue;
            if (!value.matches("[a-zA-Z0-9_-]{1,100}")) return null;
            String fieldName = name.equals("clazzid") ? "classid" : name;
            String previous = identifiers.putIfAbsent(fieldName, value);
            if (previous != null && !previous.equals(value)) return null;
            values.add(name + '=' + value);
        }
        if (!identified || host.startsWith("passport") || host.startsWith("sso.") || host.startsWith("cas.")) return null;
        values.sort(String::compareTo);
        return host + '|' + String.join("&", values);
    }

    static String assignmentFingerprint(String address) {
        String key = assignmentKey(address);
        if (key == null) return null;
        int separator = key.indexOf('|');
        String fields = assignmentFields(key.substring(separator + 1)).entrySet().stream()
                .map(field -> field.getKey() + '=' + field.getValue()).sorted().collect(Collectors.joining("&"));
        return CourseProgress.hash(key.substring(0, separator + 1) + fields);
    }

    /** Returns a higher score for identical identifiers than for a verified variant of the same assignment. */
    public static int assignmentMatch(String leftKey, String rightKey) {
        if (leftKey == null || rightKey == null) return 0;
        if (leftKey.equals(rightKey)) return 2;
        int separator = leftKey.indexOf('|');
        if (separator < 1 || rightKey.indexOf('|') != separator || !leftKey.regionMatches(0, rightKey, 0, separator)) return 0;
        var left = assignmentFields(leftKey.substring(separator + 1));
        var right = assignmentFields(rightKey.substring(separator + 1));
        if (left.isEmpty() || right.isEmpty()) return 0;
        if (left.equals(right)) return 2;
        if (!shared(left, right, "courseid")) return 0;
        boolean stableWork = sharedAssigned(left, right, "courseid") && sharedAssigned(left, right, "classid")
                && (sharedAssigned(left, right, "workid") || sharedAssigned(left, right, "homeworkid"));
        for (var field : left.entrySet()) {
            String other = right.get(field.getKey());
            if (other == null || other.equals(field.getValue())) continue;
            // A course can assign the student's answer ID only after the first submission.
            boolean answer = field.getKey().equals("answerid") || field.getKey().equals("workanswerid");
            if (!stableWork || !answer || !(unassigned(field.getValue()) || unassigned(other))) return 0;
        }
        boolean sameCourseRecord = sharedAssigned(left, right, "workrelationid") || sharedAssigned(left, right, "answerid")
                || sharedAssigned(left, right, "workanswerid");
        return sameCourseRecord || stableWork ? 1 : 0;
    }

    static List<String> distinctAssignments(Collection<String> keys) {
        if (keys.size() < 2) return List.copyOf(keys);
        var constraints = new LinkedHashMap<String, Map<String, String>>();
        for (String key : keys) {
            var fields = assignmentFields(key.substring(key.indexOf('|') + 1));
            fields.entrySet().removeIf(field -> (field.getKey().equals("answerid") || field.getKey().equals("workanswerid"))
                    && unassigned(field.getValue()));
            constraints.put(key, fields);
        }
        var specific = keys.stream().filter(key -> {
            var fields = constraints.get(key);
            return constraints.entrySet().stream().noneMatch(other -> other.getValue().size() > fields.size()
                    && other.getValue().entrySet().containsAll(fields.entrySet()) && assignmentMatch(key, other.getKey()) > 0);
        }).collect(Collectors.toList());

        var distinct = new ArrayList<String>();
        var neighborhoods = new HashSet<BitSet>();
        for (String key : specific) {
            var matches = new BitSet(specific.size());
            for (int index = 0; index < specific.size(); index++) {
                if (assignmentMatch(key, specific.get(index)) > 0) matches.set(index);
            }
            // Two variants with different matches must survive. A broad link cannot stand for conflicting answers.
            if (neighborhoods.add(matches)) distinct.add(key);
        }
        return distinct;
    }

    public static boolean matchesAssignment(String key, Collection<String> references) {
        return key != null && (references.contains(key) || references.stream().anyMatch(reference -> assignmentMatch(key, reference) > 0));
    }

    static boolean matchesUnambiguousAssignment(String key, Collection<String> references, Collection<String> known) {
        return !references.isEmpty() && !ambiguousAssignment(key, known)
                && references.stream().anyMatch(reference -> unambiguousVariant(key, reference, known));
    }

    static boolean unambiguousVariant(String key, String reference, Collection<String> known) {
        int match = assignmentMatch(key, reference);
        return match == 2 || match == 1 && !ambiguousAssignment(reference, known, key);
    }

    static boolean ambiguousAssignment(String reference, Collection<String> known) {
        return ambiguousAssignment(reference, known, null);
    }

    private static boolean ambiguousAssignment(String reference, Collection<String> known, String additional) {
        if (reference == null) return false;
        // An unassigned answer can match two formal answers that do not match each other.
        var matches = new ArrayList<String>();
        if (additional != null) matches.add(additional);
        for (String key : known) {
            if (assignmentMatch(reference, key) == 0) continue;
            for (String previous : matches) {
                if (assignmentMatch(previous, key) == 0) return true;
            }
            matches.add(key);
        }
        return false;
    }

    public static boolean issuedAnswerOf(String reference, String candidate) {
        if (assignmentMatch(reference, candidate) != 1) return false;
        var before = assignmentFields(reference.substring(reference.indexOf('|') + 1));
        var after = assignmentFields(candidate.substring(candidate.indexOf('|') + 1));
        boolean issued = false;
        for (String field : new String[]{"answerid", "workanswerid"}) {
            String oldValue = before.get(field);
            String newValue = after.get(field);
            if (oldValue == null) continue;
            if (!unassigned(oldValue) && !oldValue.equals(newValue)) return false;
            if (unassigned(oldValue) && newValue != null && !unassigned(newValue)) issued = true;
        }
        return issued;
    }

    public static boolean assignmentListFor(String key, String list) {
        if (!fullAssignmentIdentity(key) || !assignmentList(list)) return false;
        var uri = URI.create(list);
        if (!uri.getHost().equalsIgnoreCase(key.substring(0, key.indexOf('|')))) return false;
        return courseTarget(assignmentFields(key.substring(key.indexOf('|') + 1))).equals(listCourseTarget(list));
    }

    static boolean fullAssignmentIdentity(String key) {
        int separator = key == null ? -1 : key.indexOf('|');
        if (separator < 1) return false;
        var fields = assignmentFields(key.substring(separator + 1));
        return fields.containsKey("courseid") && fields.containsKey("classid");
    }

    static boolean assignedWorkIdentity(String key) {
        int separator = key == null ? -1 : key.indexOf('|');
        if (separator < 1) return false;
        var fields = assignmentFields(key.substring(separator + 1));
        if (!assigned(fields.get("courseid")) || !assigned(fields.get("classid"))) return false;
        return assigned(fields.get("workid")) || assigned(fields.get("homeworkid")) || assigned(fields.get("workrelationid"))
                || assigned(fields.get("answerid")) || assigned(fields.get("workanswerid"));
    }

    private static boolean assigned(String value) { return value != null && !unassigned(value); }

    public static String assignmentCourseTarget(String address) {
        String key = assignmentKey(address);
        int separator = key == null ? -1 : key.indexOf('|');
        if (separator < 1) return null;
        return courseTarget(assignmentFields(key.substring(separator + 1)));
    }

    public static boolean requiresAssignmentLaunch(String address) {
        return assignmentKey(address) != null && URI.create(address).getPath().toLowerCase(Locale.ROOT).matches(".*/task/?");
    }

    static String listCourseTarget(String address) {
        if (!assignmentList(address)) return null;
        String query = URI.create(address).getRawQuery();
        return query == null ? null : courseTarget(assignmentFields(query));
    }

    private static String courseTarget(Map<String, String> fields) {
        String course = fields.get("courseid");
        String section = fields.get("classid");
        return course == null || section == null ? course : course + '/' + section;
    }

    private static Map<String, String> assignmentFields(String query) {
        var fields = new HashMap<String, String>();
        for (String term : query.split("&")) {
            int divider = term.indexOf('=');
            if (divider < 1) return java.util.Collections.emptyMap();
            String name = term.substring(0, divider).toLowerCase(Locale.ROOT);
            String value = term.substring(divider + 1);
            String previous = fields.putIfAbsent(name.equals("clazzid") ? "classid" : name, value);
            if (previous != null && !previous.equals(value)) return java.util.Collections.emptyMap();
        }
        return fields;
    }

    private static boolean shared(Map<String, String> left, Map<String, String> right, String field) {
        String value = left.get(field);
        return value != null && value.equals(right.get(field));
    }

    private static boolean sharedAssigned(Map<String, String> left, Map<String, String> right, String field) {
        return shared(left, right, field) && !unassigned(left.get(field));
    }

    private static boolean unassigned(String value) {
        return "0".equals(value) || "-1".equals(value) || "null".equalsIgnoreCase(value) || "undefined".equalsIgnoreCase(value);
    }

    private static URI https(String value) {
        if (value == null || value.length() > 4096) return null;
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443) ? uri : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }
}
