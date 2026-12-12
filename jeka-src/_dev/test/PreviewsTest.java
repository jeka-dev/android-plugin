package _dev.test;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PreviewsTest {

    @TempDir
    Path tempDir;

    @Test
    void find_returnsTheTopLevelPreviewFunctions() throws Exception {
        write("com/example/ui/Screens.kt", """
                package com.example.ui

                import androidx.compose.ui.tooling.preview.Preview

                @Preview(showBackground = true)
                @Composable
                fun HomePreview() { Home() }

                @Preview
                @Preview(name = "Dark", uiMode = 0x20)
                @Composable
                private fun DetailPreview(
                ) { Detail() }

                // @Preview
                fun Commented() { }

                /* @Preview */
                fun AlsoCommented() { }

                @Composable
                fun WithParameter(@PreviewParameter(Names::class) name: String) { }

                class Holder {
                    @Preview
                    @Composable
                    fun MemberPreview() { }
                }
                """);
        write("com/example/ui/Named.kt", """
                @file:JvmName("NamedPreviews")
                package com.example.ui

                @Preview
                @Composable
                fun NamedPreview() { }
                """);
        List<?> previews = (List<?>) Internals.invokeStatic("Previews", "find", tempDir.resolve("src"));
        List<Object> composables = previews.stream().map(this::composable).toList();
        assertEquals(List.of("com.example.ui.NamedPreviews.NamedPreview", "com.example.ui.ScreensKt.HomePreview",
                "com.example.ui.ScreensKt.DetailPreview"), composables);
    }

    @Test
    void writeIndex_showsEachPreview() throws Exception {
        write("Main.kt", "package a\n@Preview\n@Composable\nfun P() {}\n");
        List<?> previews = (List<?>) Internals.invokeStatic("Previews", "find", tempDir.resolve("src"));
        Path index = (Path) Internals.invokeStatic("Previews", "writeIndex", tempDir.resolve("out"), previews);
        String html = Files.readString(index);
        assertTrue(html.contains("<img src=\"a.MainKt.P.png\""), html);
        assertTrue(html.contains("<figcaption>a.MainKt.P</figcaption>"), html);
    }

    private Object composable(Object preview) {
        try {
            return Internals.invoke(preview, "composable");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void write(String relPath, String content) throws Exception {
        Path file = tempDir.resolve("src").resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

}
