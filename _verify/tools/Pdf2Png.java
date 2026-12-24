import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

public class Pdf2Png {
    public static void main(String[] args) throws Exception {
        File pdf = new File(args[0]);
        String outBase = args[1];
        float dpi = args.length > 2 ? Float.parseFloat(args[2]) : 150f;
        try (PDDocument doc = PDDocument.load(pdf)) {
            PDFRenderer r = new PDFRenderer(doc);
            System.out.println("pages=" + doc.getNumberOfPages());
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                BufferedImage img = r.renderImageWithDPI(i, dpi);
                File out = new File(outBase + (doc.getNumberOfPages() > 1 ? "-p" + (i + 1) : "") + ".png");
                ImageIO.write(img, "png", out);
                System.out.println(out.getAbsolutePath() + " " + img.getWidth() + "x" + img.getHeight());
            }
        }
    }
}
