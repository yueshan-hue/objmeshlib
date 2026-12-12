import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.io.File;

/**
 * Reads the fallback white texture exactly the way Minecraft does (ImageIO -> ARGB int)
 * and reports the alpha channel. Minecraft's rendertype_entity_cutout shader discards any
 * fragment whose sampled alpha is below 0.1, so a white texture that decodes with a zero
 * alpha renders as nothing while entitySolid still shows it. That is the signature we saw
 * in game, and this check confirms or kills it in a second.
 */
public final class PngCheck {
    public static void main(String[] args) throws Exception {
        for (String path : args) {
            File f = new File(path);
            System.out.println("== " + f.getAbsolutePath() + " exists=" + f.isFile() + " bytes=" + f.length());
            BufferedImage img = ImageIO.read(f);
            if (img == null) {
                System.out.println("  ImageIO returned null (undecodable)");
                continue;
            }
            int w = img.getWidth();
            int h = img.getHeight();
            int argb = img.getRGB(0, 0);
            ColorModel cm = img.getColorModel();
            System.out.println("  type=" + img.getType() + " size=" + w + "x" + h
                    + " hasAlpha=" + cm.hasAlpha() + " alphaPremultiplied=" + cm.isAlphaPremultiplied()
                    + " transferType=" + cm.getTransferType());
            System.out.println(String.format("  pixel(0,0)=0x%08X  A=%d R=%d G=%d B=%d",
                    argb, (argb >>> 24) & 0xFF, (argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF));
        }
    }
}
