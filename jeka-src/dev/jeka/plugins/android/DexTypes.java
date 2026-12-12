package dev.jeka.plugins.android;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reads the types referenced by dex files, from their type table.
 */
final class DexTypes {

    private DexTypes() {
    }

    /**
     * Returns the descriptors of the types of the specified dex files, as 'Lj$/time/LocalDate;'.
     */
    static Set<String> types(List<Path> dexFiles) {
        Set<String> result = new TreeSet<>();
        for (Path dex : dexFiles) {
            try {
                result.addAll(types(Files.readAllBytes(dex)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return result;
    }

    static Set<String> types(byte[] dex) {
        ByteBuffer buffer = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
        if (dex.length < 0x70 || dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x') {
            throw new IllegalArgumentException("Not a dex file.");
        }
        int stringIdsOffset = buffer.getInt(0x3C);
        int typeIdsSize = buffer.getInt(0x40);
        int typeIdsOffset = buffer.getInt(0x44);
        Set<String> result = new TreeSet<>();
        for (int i = 0; i < typeIdsSize; i++) {
            int descriptorIndex = buffer.getInt(typeIdsOffset + i * 4);
            int stringDataOffset = buffer.getInt(stringIdsOffset + descriptorIndex * 4);
            result.add(readString(dex, stringDataOffset));
        }
        return result;
    }

    // A string_data_item: its length in UTF-16 units (uleb128), then the MUTF-8 bytes ended by 0
    private static String readString(byte[] dex, int offset) {
        int position = offset;
        while ((dex[position] & 0x80) != 0) {
            position++;
        }
        position++;
        int end = position;
        while (dex[end] != 0) {
            end++;
        }
        return new String(dex, position, end - position, StandardCharsets.UTF_8);
    }

    /**
     * Keep rules for the classes of the desugared library (j$.*) referenced by the specified dex files.
     */
    static String desugaredLibraryKeepRules(List<Path> appDexFiles) {
        StringBuilder sb = new StringBuilder("# Classes of the desugared library used by the app\n");
        for (String descriptor : types(appDexFiles)) {
            String type = descriptor.replaceFirst("^\\[+", "");
            if (type.startsWith("Lj$/") && type.endsWith(";")) {
                String className = type.substring(1, type.length() - 1).replace('/', '.');
                sb.append("-keep class ").append(className).append(" { *; }\n");
            }
        }
        return sb.toString();
    }

}
