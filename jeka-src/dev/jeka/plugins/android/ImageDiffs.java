package dev.jeka.plugins.android;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Compares two images pixel by pixel, and draws their differences.
 */
final class ImageDiffs {

    private ImageDiffs() {
    }

    /**
     * @param differentPixels Number of pixels differing by more than the tolerance; all of them if sizes differ.
     */
    record Diff(boolean sameSize, long differentPixels, long totalPixels) {

        double percent() {
            return totalPixels == 0 ? 0 : 100.0 * differentPixels / totalPixels;
        }
    }

    /**
     * Compares the images, writing an image of the differences in red over the expected one, faded, if diffTarget
     * is not null and they differ.
     *
     * @param tolerance The maximum difference of a color channel, 0 to 255, for pixels to be considered the same.
     */
    static Diff compare(Path expected, Path actual, int tolerance, Path diffTarget) {
        BufferedImage expectedImage = read(expected);
        BufferedImage actualImage = read(actual);
        int width = expectedImage.getWidth();
        int height = expectedImage.getHeight();
        if (width != actualImage.getWidth() || height != actualImage.getHeight()) {
            long total = (long) Math.max(width * height, actualImage.getWidth() * actualImage.getHeight());
            return new Diff(false, total, total);
        }
        BufferedImage diffImage = diffTarget == null ? null
                : new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        long different = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int expectedPixel = expectedImage.getRGB(x, y);
                boolean differs = differs(expectedPixel, actualImage.getRGB(x, y), tolerance);
                if (differs) {
                    different++;
                }
                if (diffImage != null) {
                    diffImage.setRGB(x, y, differs ? 0xFF0000 : faded(expectedPixel));
                }
            }
        }
        if (diffImage != null && different > 0) {
            write(diffImage, diffTarget);
        }
        return new Diff(true, different, (long) width * height);
    }

    private static boolean differs(int pixel1, int pixel2, int tolerance) {
        for (int shift = 0; shift <= 24; shift += 8) {
            if (Math.abs(((pixel1 >> shift) & 0xFF) - ((pixel2 >> shift) & 0xFF)) > tolerance) {
                return true;
            }
        }
        return false;
    }

    private static int faded(int pixel) {
        int gray = (((pixel >> 16) & 0xFF) + ((pixel >> 8) & 0xFF) + (pixel & 0xFF)) / 3;
        int light = 200 + gray * 55 / 255;
        return (light << 16) | (light << 8) | light;
    }

    private static BufferedImage read(Path file) {
        try {
            BufferedImage image = ImageIO.read(file.toFile());
            if (image == null) {
                throw new IllegalStateException("Not an image: " + file);
            }
            return image;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    private static void write(BufferedImage image, Path target) {
        try {
            Files.createDirectories(target.getParent());
            ImageIO.write(image, "png", target.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + target, e);
        }
    }

}
