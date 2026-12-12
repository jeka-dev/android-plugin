package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DexTypesTest {

    @TempDir
    Path tempDir;

    @Test
    void readsTheTypeTable_andKeepsTheDesugaredLibraryClasses() throws Exception {
        Path dex = tempDir.resolve("classes.dex");
        Files.write(dex, dex(List.of("Lcom/example/Main;", "Lj$/time/LocalDate;", "[Lj$/util/Optional;", "I")));
        assertEquals(Set.of("Lcom/example/Main;", "Lj$/time/LocalDate;", "[Lj$/util/Optional;", "I"),
                Internals.invokeStatic("DexTypes", "types", List.of(dex)));
        String rules = (String) Internals.invokeStatic("DexTypes", "desugaredLibraryKeepRules", List.of(dex));
        assertTrue(rules.contains("-keep class j$.time.LocalDate { *; }"), rules);
        assertTrue(rules.contains("-keep class j$.util.Optional { *; }"), rules);
        assertFalse(rules.contains("com.example"), rules);
    }

    // A dex with only the header, the string ids, the type ids and the string data
    private static byte[] dex(List<String> descriptors) {
        int count = descriptors.size();
        int stringIdsOffset = 0x70;
        int typeIdsOffset = stringIdsOffset + 4 * count;
        int dataOffset = typeIdsOffset + 4 * count;
        ByteBuffer data = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
        int[] stringOffsets = new int[count];
        for (int i = 0; i < count; i++) {
            byte[] bytes = descriptors.get(i).getBytes(StandardCharsets.UTF_8);
            stringOffsets[i] = dataOffset + data.position();
            data.put((byte) bytes.length);  // uleb128 length, below 128
            data.put(bytes);
            data.put((byte) 0);
        }
        ByteBuffer dex = ByteBuffer.allocate(dataOffset + data.position()).order(ByteOrder.LITTLE_ENDIAN);
        dex.put("dex\n039\0".getBytes(StandardCharsets.ISO_8859_1));
        dex.putInt(0x38, count);
        dex.putInt(0x3C, stringIdsOffset);
        dex.putInt(0x40, count);
        dex.putInt(0x44, typeIdsOffset);
        for (int i = 0; i < count; i++) {
            dex.putInt(stringIdsOffset + 4 * i, stringOffsets[i]);
            dex.putInt(typeIdsOffset + 4 * i, i);
        }
        dex.position(dataOffset);
        dex.put(data.array(), 0, data.position());
        return dex.array();
    }

}
