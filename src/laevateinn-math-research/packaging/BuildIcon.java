import javax.imageio.ImageIO;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

/** Produce the game window PNG and the PNG-backed Windows icon from one master. */
final class BuildIcon {
    private static final int[] SIZES = {16, 20, 24, 32, 40, 48, 64, 128, 256};

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Expected input PNG and output folder");
        var master = ImageIO.read(Path.of(args[0]).toFile());
        if (master == null || master.getWidth() != master.getHeight() || master.getWidth() < 256) {
            throw new IOException("Expected a square master of at least 256 pixels");
        }
        var frames = new ArrayList<byte[]>();
        for (int size : SIZES) {
            var frame = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            var graphics = frame.createGraphics();
            try {
                var scaled = master.getScaledInstance(size, size, Image.SCALE_AREA_AVERAGING);
                if (!graphics.drawImage(scaled, 0, 0, null)) throw new IOException("Incomplete frame");
            } finally {
                graphics.dispose();
            }
            var png = new ByteArrayOutputStream();
            ImageIO.write(frame, "png", png);
            frames.add(png.toByteArray());
        }
        int offset = 6 + 16 * SIZES.length;
        var ico = ByteBuffer.allocate(offset + frames.stream().mapToInt(f -> f.length).sum())
                .order(ByteOrder.LITTLE_ENDIAN);
        ico.putShort((short) 0).putShort((short) 1).putShort((short) SIZES.length);
        for (int i = 0; i < SIZES.length; i++) {
            byte side = (byte) SIZES[i]; // ICO encodes 256 as zero.
            int length = frames.get(i).length;
            ico.put(side).put(side).putShort((short) 0).putShort((short) 1).putShort((short) 32);
            ico.putInt(length).putInt(offset);
            offset += length;
        }
        frames.forEach(ico::put);
        var out = Files.createDirectories(Path.of(args[1]));
        Files.write(out.resolve("laevateinn.png"), frames.getLast());
        Files.write(out.resolve("laevateinn.ico"), ico.array());
    }
}
