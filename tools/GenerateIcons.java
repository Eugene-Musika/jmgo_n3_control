import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayDeque;
import javax.imageio.ImageIO;

/**
 * Generates Android Adaptive Icon layers (432x432 xxxhdpi), legacy icon (256x256),
 * and Android TV Leanback banner (320x180) from tools/source_icon.png with zero white-border artifacts.
 */
public final class GenerateIcons {
    public static void main(String[] args) throws Exception {
        File root = args.length > 0 ? new File(args[0]) : new File(".");
        File drawDir = new File(root, "res/drawable");
        drawDir.mkdirs();

        File srcFile = new File(root, "tools/source_icon.png");
        BufferedImage rawGear = ImageIO.read(srcFile);
        BufferedImage cleanGear = extractGearWithCleanAlpha(rawGear);

        BufferedImage bg = renderBackground(432);
        BufferedImage fg = renderForeground(432, cleanGear);

        ImageIO.write(bg, "PNG", new File(drawDir, "ic_launcher_bg.png"));
        ImageIO.write(fg, "PNG", new File(drawDir, "ic_launcher_fg.png"));

        // Legacy icon.png (256x256 circular/full-bleed composite)
        BufferedImage legacy = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        Graphics2D gl = legacy.createGraphics();
        enableQuality(gl);
        gl.drawImage(bg, 0, 0, 256, 256, null);
        int gearSz = 196;
        int off = (256 - gearSz) / 2;
        gl.drawImage(cleanGear, off, off, gearSz, gearSz, null);
        gl.dispose();
        ImageIO.write(legacy, "PNG", new File(drawDir, "icon.png"));

        // Leanback TV Banner (320x180)
        BufferedImage banner = renderBanner(320, 180, cleanGear);
        ImageIO.write(banner, "PNG", new File(drawDir, "banner.png"));

        System.out.println("Generated icons from tools/source_icon.png successfully.");
    }

    /**
     * Flood-fills from image borders to remove any opaque white outer background while preserving
     * 100% of the white ring inside the gear, with smooth edge feathering against the grey gear teeth.
     */
    private static BufferedImage extractGearWithCleanAlpha(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);

        // Check if corner is already transparent
        int c0 = src.getRGB(0, 0);
        int a0 = (c0 >>> 24) & 0xFF;
        if (a0 < 16) {
            Graphics2D g = out.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.dispose();
            return cropToBoundingBox(out);
        }

        boolean[] visited = new boolean[w * h];
        boolean[] outside = new boolean[w * h];
        ArrayDeque<Integer> q = new ArrayDeque<>();

        int[] seeds = {0, w - 1, (h - 1) * w, (h - 1) * w + (w - 1)};
        for (int s : seeds) {
            visited[s] = true;
            outside[s] = true;
            q.add(s);
        }

        int[] dx = {1, -1, 0, 0};
        int[] dy = {0, 0, 1, -1};

        while (!q.isEmpty()) {
            int cur = q.removeFirst();
            int cx = cur % w;
            int cy = cur / w;
            for (int d = 0; d < 4; d++) {
                int nx = cx + dx[d];
                int ny = cy + dy[d];
                if (nx < 0 || nx >= w || ny < 0 || ny >= h) continue;
                int ni = ny * w + nx;
                if (visited[ni]) continue;
                visited[ni] = true;
                int rgb = src.getRGB(nx, ny);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                // White / near-white exterior background (grey gear teeth sit around R=110..135)
                if (r >= 232 && g >= 232 && b >= 232) {
                    outside[ni] = true;
                    q.addLast(ni);
                }
            }
        }

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int idx = y * w + x;
                int rgb = src.getRGB(x, y);
                if (outside[idx]) {
                    out.setRGB(x, y, 0x00000000);
                } else {
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    int lum = (r + g + b) / 3;
                    // Smooth anti-aliased fringe pixels touching exterior background
                    boolean touchesOutside =
                            (x > 0 && outside[idx - 1]) || (x + 1 < w && outside[idx + 1]) ||
                            (y > 0 && outside[idx - w]) || (y + 1 < h && outside[idx + w]);
                    if (touchesOutside && lum > 145) {
                        // De-halo white matte from antialiased edge pixel and scale alpha
                        int alpha = Math.max(0, Math.min(255, (245 - lum) * 255 / 105));
                        int gr = 114, gg = 124, gb = 132;
                        out.setRGB(x, y, (alpha << 24) | (gr << 16) | (gg << 8) | gb);
                    } else {
                        out.setRGB(x, y, (0xFF << 24) | (rgb & 0xFFFFFF));
                    }
                }
            }
        }
        return cropToBoundingBox(out);
    }

    private static BufferedImage cropToBoundingBox(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int minX = w, minY = h, maxX = 0, maxY = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) > 10) {
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX <= minX || maxY <= minY) return img;
        int bw = maxX - minX + 1;
        int bh = maxY - minY + 1;
        int side = Math.max(bw, bh);
        BufferedImage sq = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = sq.createGraphics();
        g.drawImage(img, (side - bw) / 2, (side - bh) / 2, (side - bw) / 2 + bw, (side - bh) / 2 + bh,
                minX, minY, maxX + 1, maxY + 1, null);
        g.dispose();
        return sq;
    }

    private static void enableQuality(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }

    private static BufferedImage renderBackground(int size) {
        // 100% opaque dark slate-navy plate so OS circular mask NEVER shows white borders
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        enableQuality(g);

        GradientPaint baseGrad = new GradientPaint(
                0, 0, new Color(0x1E, 0x29, 0x3B),
                size, size, new Color(0x0B, 0x11, 0x20));
        g.setPaint(baseGrad);
        g.fillRect(0, 0, size, size);

        RadialGradientPaint glow = new RadialGradientPaint(
                new Point2D.Float(size * 0.38f, size * 0.32f),
                size * 0.52f,
                new float[]{0f, 0.6f, 1f},
                new Color[]{
                        new Color(0x38, 0xBD, 0xF8, 65),
                        new Color(0x1E, 0x3A, 0x8A, 35),
                        new Color(0x0B, 0x11, 0x20, 0)
                });
        g.setPaint(glow);
        g.fillRect(0, 0, size, size);

        g.dispose();
        return img;
    }

    private static BufferedImage renderForeground(int size, BufferedImage gear) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        enableQuality(g);

        // Adaptive icon visible circle on Google TV is ~288px (72dp), safe zone is 264px (66dp).
        // Drawing the cropped gear at 236x236 fills ~82% of the circle with generous breathing room and zero tooth clipping!
        int gearSize = 236;
        int x = (size - gearSize) / 2;
        int y = (size - gearSize) / 2;

        // Subtle soft shadow under gear
        RadialGradientPaint shadow = new RadialGradientPaint(
                new Point2D.Float(size * 0.5f, size * 0.5f + 6f),
                gearSize * 0.52f,
                new float[]{0.65f, 1.0f},
                new Color[]{new Color(0, 0, 0, 125), new Color(0, 0, 0, 0)});
        g.setPaint(shadow);
        g.fill(new Ellipse2D.Float(x - 6, y, gearSize + 12, gearSize + 12));

        g.drawImage(gear, x, y, gearSize, gearSize, null);
        g.dispose();
        return img;
    }

    private static BufferedImage renderBanner(int w, int h, BufferedImage gear) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        enableQuality(g);

        GradientPaint gp = new GradientPaint(0, 0, new Color(0x1E, 0x29, 0x3B), w, h, new Color(0x0B, 0x11, 0x20));
        g.setPaint(gp);
        g.fillRect(0, 0, w, h);

        int iconSz = 122;
        g.drawImage(gear, 22, (h - iconSz) / 2, iconSz, iconSz, null);

        g.setColor(new Color(0xF8, 0xFA, 0xFC));
        g.setFont(new Font("SansSerif", Font.BOLD, 24));
        g.drawString("JMGO N3", 162, 78);

        g.setColor(new Color(0x38, 0xBD, 0xF8));
        g.setFont(new Font("SansSerif", Font.BOLD, 20));
        g.drawString("Control", 162, 106);

        g.setColor(new Color(0x94, 0xA3, 0xB8));
        g.setFont(new Font("SansSerif", Font.PLAIN, 12));
        g.drawString("Auto Lux & PS5", 162, 128);

        g.dispose();
        return img;
    }
}
