package dev.jeka.plugins.android;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the class files of an <code>R</code> class and of its nested classes (<code>R$string</code>...), as javac
 * would compile them from source, without compiling: an app depends on hundreds of R classes, compiled again by each
 * module otherwise. As the Android Gradle plugin, the fields are not final: they are set by the static initializer.
 */
final class RClassBytecode {

    /**
     * A field of a nested class: an int, or an int array if <code>values</code> is not null.
     */
    record Field(String name, int value, int[] values) {
    }

    private static final int JAVA_8 = 52;

    private static final int ACC_PUBLIC = 0x0001;
    private static final int ACC_PRIVATE = 0x0002;
    private static final int ACC_STATIC = 0x0008;
    private static final int ACC_FINAL = 0x0010;
    private static final int ACC_SUPER = 0x0020;

    // Code of a method is limited to 65535 bytes: the initialization of the fields is split beyond this size
    private static final int MAX_METHOD_CODE = 60_000;

    private RClassBytecode() {
    }

    /**
     * Returns the class files of the R class of the specified package, keyed by their path, as
     * <i>com/example/R$string.class</i>.
     */
    static Map<String, byte[]> classFiles(String packageName, Map<String, List<Field>> fieldsByType) {
        String outer = packageName.replace('.', '/') + "/R";
        Map<String, byte[]> result = new LinkedHashMap<>();
        result.put(outer + ".class", outerClass(outer, new ArrayList<>(fieldsByType.keySet())));
        fieldsByType.forEach((type, fields) ->
                result.put(outer + "$" + type + ".class", nestedClass(outer, type, fields)));
        return result;
    }

    private static byte[] outerClass(String outer, List<String> types) {
        ConstantPool pool = new ConstantPool();
        int thisClass = pool.classRef(outer);
        int superClass = pool.classRef("java/lang/Object");
        int innerClassesName = pool.utf8("InnerClasses");
        List<int[]> innerEntries = new ArrayList<>();
        for (String type : types) {
            innerEntries.add(new int[] {pool.classRef(outer + "$" + type), thisClass, pool.utf8(type)});
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(body)) {
            out.writeShort(ACC_PUBLIC | ACC_FINAL | ACC_SUPER);
            out.writeShort(thisClass);
            out.writeShort(superClass);
            out.writeShort(0);  // interfaces
            out.writeShort(0);  // fields
            out.writeShort(0);  // methods
            out.writeShort(1);  // attributes
            writeInnerClasses(out, innerClassesName, innerEntries);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return classFile(pool, body.toByteArray());
    }

    private static byte[] nestedClass(String outer, String type, List<Field> fields) {
        String name = outer + "$" + type;
        ConstantPool pool = new ConstantPool();
        int thisClass = pool.classRef(name);
        int superClass = pool.classRef("java/lang/Object");
        int codeName = pool.utf8("Code");
        int innerClassesName = pool.utf8("InnerClasses");
        int voidDescriptor = pool.utf8("()V");

        // Initialization of each field, split into methods of limited size
        List<ByteArrayOutputStream> chunks = new ArrayList<>();
        ByteArrayOutputStream chunk = new ByteArrayOutputStream();
        for (Field field : fields) {
            ByteArrayOutputStream statement = new ByteArrayOutputStream();
            if (field.values() == null) {
                pushInt(statement, pool, field.value());
            } else {
                pushInt(statement, pool, field.values().length);
                statement.write(0xbc);  // newarray
                statement.write(10);    // int
                for (int i = 0; i < field.values().length; i++) {
                    statement.write(0x59);  // dup
                    pushInt(statement, pool, i);
                    pushInt(statement, pool, field.values()[i]);
                    statement.write(0x4f);  // iastore
                }
            }
            statement.write(0xb3);  // putstatic
            writeShort(statement, pool.fieldRef(name, field.name(), field.values() == null ? "I" : "[I"));
            if (chunk.size() + statement.size() > MAX_METHOD_CODE && chunk.size() > 0) {
                chunks.add(chunk);
                chunk = new ByteArrayOutputStream();
            }
            chunk.writeBytes(statement.toByteArray());
        }
        chunks.add(chunk);

        // <clinit>, which calls the init methods if the initialization is split
        List<int[]> methods = new ArrayList<>();  // access, name, code index in codes
        List<byte[]> codes = new ArrayList<>();
        if (chunks.size() == 1) {
            ByteArrayOutputStream code = chunks.get(0);
            code.write(0xb1);  // return
            methods.add(new int[] {ACC_STATIC, pool.utf8("<clinit>"), codes.size()});
            codes.add(code.toByteArray());
        } else {
            ByteArrayOutputStream clinit = new ByteArrayOutputStream();
            for (int i = 0; i < chunks.size(); i++) {
                String initName = "init" + i;
                ByteArrayOutputStream code = chunks.get(i);
                code.write(0xb1);  // return
                methods.add(new int[] {ACC_PRIVATE | ACC_STATIC, pool.utf8(initName), codes.size()});
                codes.add(code.toByteArray());
                clinit.write(0xb8);  // invokestatic
                writeShort(clinit, pool.methodRef(name, initName, "()V"));
            }
            clinit.write(0xb1);  // return
            methods.add(new int[] {ACC_STATIC, pool.utf8("<clinit>"), codes.size()});
            codes.add(clinit.toByteArray());
        }
        if (pool.size() > 0xFFFF) {
            throw new IllegalStateException("Too many resources of type '" + type + "' for the class " + name);
        }

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(body)) {
            out.writeShort(ACC_PUBLIC | ACC_FINAL | ACC_SUPER);
            out.writeShort(thisClass);
            out.writeShort(superClass);
            out.writeShort(0);  // interfaces
            out.writeShort(fields.size());
            for (Field field : fields) {
                out.writeShort(ACC_PUBLIC | ACC_STATIC);
                out.writeShort(pool.utf8(field.name()));
                out.writeShort(pool.utf8(field.values() == null ? "I" : "[I"));
                out.writeShort(0);
            }
            out.writeShort(methods.size());
            for (int[] method : methods) {
                byte[] code = codes.get(method[2]);
                out.writeShort(method[0]);
                out.writeShort(method[1]);
                out.writeShort(voidDescriptor);
                out.writeShort(1);  // attributes: Code
                out.writeShort(codeName);
                out.writeInt(12 + code.length);
                out.writeShort(4);  // max stack: array, array, index, value
                out.writeShort(0);  // max locals
                out.writeInt(code.length);
                out.write(code);
                out.writeShort(0);  // exception table
                out.writeShort(0);  // attributes
            }
            out.writeShort(1);  // attributes
            writeInnerClasses(out, innerClassesName,
                    List.<int[]>of(new int[] {thisClass, pool.classRef(outer), pool.utf8(type)}));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return classFile(pool, body.toByteArray());
    }

    // The nested classes are public static final, so that javac finds R.string from the R class
    private static void writeInnerClasses(DataOutputStream out, int attributeName, List<int[]> entries)
            throws IOException {
        out.writeShort(attributeName);
        out.writeInt(2 + 8 * entries.size());
        out.writeShort(entries.size());
        for (int[] entry : entries) {
            out.writeShort(entry[0]);
            out.writeShort(entry[1]);
            out.writeShort(entry[2]);
            out.writeShort(ACC_PUBLIC | ACC_STATIC | ACC_FINAL);
        }
    }

    private static byte[] classFile(ConstantPool pool, byte[] body) {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(result)) {
            out.writeInt(0xCAFEBABE);
            out.writeShort(0);
            out.writeShort(JAVA_8);
            out.writeShort(pool.size() + 1);
            out.write(pool.bytes());
            out.write(body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result.toByteArray();
    }

    private static void pushInt(ByteArrayOutputStream code, ConstantPool pool, int value) {
        if (value >= -1 && value <= 5) {
            code.write(0x03 + value);  // iconst_<value>
        } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
            code.write(0x10);  // bipush
            code.write(value);
        } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
            code.write(0x11);  // sipush
            writeShort(code, value);
        } else {
            code.write(0x13);  // ldc_w
            writeShort(code, pool.integer(value));
        }
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    /**
     * Constant pool: entries are created once, and indexed from 1.
     */
    private static final class ConstantPool {

        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        private final DataOutputStream out = new DataOutputStream(bytes);

        private final Map<String, Integer> indexes = new HashMap<>();

        private int size;

        int size() {
            return size;
        }

        byte[] bytes() {
            return bytes.toByteArray();
        }

        int utf8(String value) {
            return entry("utf8:" + value, () -> {
                out.writeByte(1);
                out.writeUTF(value);
            });
        }

        int integer(int value) {
            return entry("int:" + value, () -> {
                out.writeByte(3);
                out.writeInt(value);
            });
        }

        int classRef(String internalName) {
            int name = utf8(internalName);
            return entry("class:" + internalName, () -> {
                out.writeByte(7);
                out.writeShort(name);
            });
        }

        int fieldRef(String owner, String name, String descriptor) {
            return memberRef(9, owner, name, descriptor);
        }

        int methodRef(String owner, String name, String descriptor) {
            return memberRef(10, owner, name, descriptor);
        }

        private int memberRef(int tag, String owner, String name, String descriptor) {
            int ownerIndex = classRef(owner);
            int nameIndex = utf8(name);
            int descriptorIndex = utf8(descriptor);
            int nameAndType = entry("nat:" + name + ":" + descriptor, () -> {
                out.writeByte(12);
                out.writeShort(nameIndex);
                out.writeShort(descriptorIndex);
            });
            return entry("ref" + tag + ":" + owner + "." + name + ":" + descriptor, () -> {
                out.writeByte(tag);
                out.writeShort(ownerIndex);
                out.writeShort(nameAndType);
            });
        }

        private interface Writer {
            void write() throws IOException;
        }

        private int entry(String key, Writer writer) {
            Integer existing = indexes.get(key);
            if (existing != null) {
                return existing;
            }
            try {
                writer.write();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            size++;
            indexes.put(key, size);
            return size;
        }
    }

}
