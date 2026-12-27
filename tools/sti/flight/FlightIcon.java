import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.nio.*;
import java.nio.file.*;

/** Native launcher icon. Generate multi-resolution PNG-in-ICO from the trace mark. */
class FlightIcon {
    public static void main(String[] args) throws Exception {
        int[] sizes = {16,24,32,48,64,128,256};
        ByteBuffer toc = ByteBuffer.allocate(6+16*sizes.length).order(ByteOrder.LITTLE_ENDIAN);
        toc.putShort((short)0).putShort((short)1).putShort((short)sizes.length);
        ByteArrayOutputStream images = new ByteArrayOutputStream();
        for (int n : sizes) {
            BufferedImage img = new BufferedImage(n,n,BufferedImage.TYPE_INT_ARGB);
            Graphics2D g=img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.scale(n/48.,n/48.);
            g.setColor(new Color(0x101d2b));g.fillRoundRect(1,1,46,46,12,12);
            g.setColor(new Color(0x55decc));
            g.setStroke(new BasicStroke(3.7f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
            g.drawPolyline(new int[]{6,14,20,26,31,41},new int[]{27,27,11,37,21,21},6);
            g.dispose();
            int start = images.size();
            ImageIO.write(img,"png",images);
            toc.put((byte)n).put((byte)n).putShort((short)0).putShort((short)1).putShort((short)32)
               .putInt(images.size()-start).putInt(toc.capacity()+start);
        }
        try (var out = Files.newOutputStream(Path.of(args[0]))) {
            out.write(toc.array()); images.writeTo(out);
        }
    }
}
