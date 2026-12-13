import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;

/**
 * 把 spine-libgdx 4.3.5 的 com.esotericsoftware.spine.* 重定位到 spine4.com.esotericsoftware.spine.*，
 * 让 3.8 与 4.x 两套运行时能同时存在于同一个 APK（同包名无法共存）。
 *
 * 用法：java Relocate <输入 jar> <输出 jar>
 */
public class Relocate {

    private static final String FROM = "com/esotericsoftware/spine";
    private static final String TO = "spine4/com/esotericsoftware/spine";

    public static void main(String[] args) throws Exception {
        File in = new File(args[0]);
        File out = new File(args[1]);
        // 注意：ASM 的 SimpleRemapper 是**整名精确匹配**，用它做包重定位等于什么都没改
        // （只换了 jar 内的路径，类里的 this_class / 引用仍然指向旧包，运行时会与
        // 3.8 运行时撞成重复类）。这里必须自己实现前缀替换。
        Remapper remapper = new Remapper() {
            @Override
            public String map(String internalName) {
                return internalName.startsWith(FROM) ? TO + internalName.substring(FROM.length())
                    : internalName;
            }
        };

        int relocated = 0;
        try (JarFile jar = new JarFile(in);
             ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                byte[] data;
                try (InputStream is = jar.getInputStream(entry)) {
                    data = readAll(is);
                }

                if (name.endsWith(".class")) {
                    String internal = name.substring(0, name.length() - 6);
                    String target = internal.startsWith(FROM) ? TO + internal.substring(FROM.length()) : internal;
                    ClassReader reader = new ClassReader(data);
                    ClassWriter writer = new ClassWriter(0);
                    ClassRemapper classRemapper = new ClassRemapper(writer, remapper);
                    reader.accept(classRemapper, 0);
                    zos.putNextEntry(new ZipEntry(target + ".class"));
                    zos.write(writer.toByteArray());
                    zos.closeEntry();
                    if (internal.startsWith(FROM)) relocated++;
                    continue;
                }

                // 资源（MANIFEST 等）原样保留，但去掉签名文件（重定位后签名必然失效）
                String upper = name.toUpperCase(Locale.ROOT);
                if (upper.startsWith("META-INF/") &&
                    (upper.endsWith(".SF") || upper.endsWith(".DSA") || upper.endsWith(".RSA") ||
                        upper.startsWith("META-INF/SIG-"))) {
                    continue;
                }
                zos.putNextEntry(new ZipEntry(name));
                zos.write(data);
                zos.closeEntry();
            }
        }
        System.out.println("relocated classes=" + relocated + " -> " + out.getAbsolutePath()
            + " (" + out.length() + " bytes)");
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
