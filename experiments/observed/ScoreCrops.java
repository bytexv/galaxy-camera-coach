package dev.stillpoint.camera;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

/** Offline extractor. All source images remain local. */
public final class ScoreCrops {
    private static double[] observe(BufferedImage image, String[] row, int pos) {
        int x = Integer.parseInt(row[pos]), y = Integer.parseInt(row[pos+1]);
        int w = Integer.parseInt(row[pos+2]), h = Integer.parseInt(row[pos+3]);
        if (x<0 || y<0 || w<2 || h<2 || x+w>image.getWidth() || y+h>image.getHeight())
            throw new IllegalArgumentException("Rectangle outside verified photo");
        int[] grid = new int[ObservedFeatures.W*ObservedFeatures.H];
        for (int j=0; j<ObservedFeatures.H; j++) {
            for (int i=0; i<ObservedFeatures.W; i++) {
                // Average four samples per grid cell to limit aliasing across resized copies.
                int total = 0;
                for (int v=0; v<2; v++) {
                    int py = y+(int)((j+(v+.5)/2)*h/ObservedFeatures.H);
                    for (int u=0; u<2; u++) {
                        int px = x+(int)((i+(u+.5)/2)*w/ObservedFeatures.W);
                        int rgb = image.getRGB(px,py);
                        total += (77*((rgb>>16)&255)+150*((rgb>>8)&255)+29*(rgb&255)+128)>>8;
                    }
                }
                grid[j*ObservedFeatures.W+i]=(total+2)/4;
            }
        }
        return ObservedFeatures.extract(grid);
    }

    public static void main(String[] args) throws IOException {
        if (args.length!=2) throw new IllegalArgumentException("observed.tsv feature-output.tsv");
        String expect="scene_id\tgroup\tsource_path\tax\tay\taw\tah\tbx\tby\tbw\tbh\tvotes_a\tvotes_b";
        Map<String, double[]> cache = new HashMap<>();
        String lastPath = "";
        BufferedImage image=null;
        try (BufferedReader in=Files.newBufferedReader(Path.of(args[0]));
             BufferedWriter out=Files.newBufferedWriter(Path.of(args[1]),StandardCharsets.UTF_8)) {
            if (!expect.equals(in.readLine())) throw new IllegalArgumentException("Unexpected TSV header");
            out.write("scene_id\tgroup\tvotes_a\tvotes_b\tequal_size");
            for (String side : new String[]{"a_","b_"})
                for (String name : ObservedFeatures.NAMES) out.write("\t"+side+name);
            out.newLine();
            String line;
            while ((line=in.readLine())!=null) {
                String[] row=line.split("\t",-1);
                if (row.length!=13) throw new IllegalArgumentException("Malformed pair row");
                if (!lastPath.equals(row[2])) {
                    image=ImageIO.read(new File(row[2]));
                    if (image==null) throw new IOException("Unsupported local photo for scene "+row[0]);
                    lastPath=row[2]; cache.clear();
                }
                out.write(String.join("\t",row[0],row[1],row[11],row[12],
                        row[5].equals(row[9]) && row[6].equals(row[10])?"1":"0"));
                for (int pos : new int[]{3,7}) {
                    String key=String.join(",",Arrays.copyOfRange(row,pos,pos+4));
                    double[] fv=cache.get(key);
                    if (fv==null) { fv=observe(image,row,pos); cache.put(key,fv); }
                    for (double value : fv) out.write("\t"+value);
                }
                out.newLine();
            }
        }
    }
}
