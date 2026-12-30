package _dev.test;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/** The groups of classes that a debug build dexes again together. */
class DexGroupsTest {

    private final Map<String, byte[]> classes = new TreeMap<>();

    @Test
    void smallProject_hasOneGroup() throws Exception {
        add(0, 50);
        assertEquals(1, groups().size());
    }

    @Test
    void nestedClasses_areWithTheirOuterClass() throws Exception {
        add(0, 300);
        for (Map<String, byte[]> group : groups()) {
            for (String name : group.keySet()) {
                String outer = name.replaceFirst("\\$.*", ".class");
                assertTrue(group.containsKey(outer), name + " without " + outer);
            }
        }
    }

    @Test
    void newClass_changesOneGroupOnly() throws Exception {
        add(0, 300);
        List<Set<String>> before = groups().stream().map(Map::keySet).toList();
        assertTrue(before.size() > 4, before.size() + " groups");
        assertEquals(classes.keySet(), before.stream().collect(TreeSet::new, Set::addAll, Set::addAll));
        add(300, 301);
        List<Set<String>> after = groups().stream().map(Map::keySet).toList();
        int largest = before.stream().mapToInt(Set::size).max().orElseThrow();
        assertTrue(largest < 3 * classes.size() / before.size(), "a group of " + largest + " classes");
        assertEquals(1, after.stream().filter(group -> !before.contains(group)).count());
    }

    // A class with a nested one, in several packages
    private void add(int from, int to) {
        for (int i = from; i < to; i++) {
            String name = "com/example/p" + i % 7 + "/C" + i;
            classes.put(name + ".class", new byte[0]);
            if (from == 0 && to > 50) {
                classes.put(name + "$Nested$1.class", new byte[0]);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, byte[]>> groups() throws Exception {
        return (List<Map<String, byte[]>>) Internals.invokeStatic("Dexer", "groups", classes);
    }
}
