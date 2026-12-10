import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import javax.imageio.ImageIO;

/** Center-sample both release resolutions from the neutral, displayed-orientation pixels. */
public final class PackFrames {
    static void frame(DataOutputStream out, BufferedImage image, double nx, double ny,
                      int width, int height, int limit) throws IOException {
        float scale=Math.min(1f,limit/(float)Math.max(width,height));
        int w=Math.max(1,Math.round(width*scale)), h=Math.max(1,Math.round(height*scale));
        out.writeInt(w); out.writeInt(h);
        byte[] buffer=new byte[w*3];
        for(int y=0;y<h;y++) {
            int sy=(int)Math.floor(ny+(y+.5)*height/h);
            for(int x=0;x<w;x++) {
                int sx=(int)Math.floor(nx+(x+.5)*width/w);
                int rgb=image.getRGB(sx,sy);
                buffer[x*3]=(byte)(rgb>>16);
                buffer[x*3+1]=(byte)(rgb>>8);
                buffer[x*3+2]=(byte)rgb;
            }
            out.write(buffer);
        }
    }
    public static void main(String[] args) throws IOException {
        Path source=Path.of(args[0]).toAbsolutePath(), dest=Path.of(args[1]);
        List<String> lines=Files.readAllLines(source);
        if(!lines.get(0).equals("scene_id\tsource_path\tax\tay\tbx\tby\tw\th\tpreferred"))
            throw new IOException("Unexpected pairs schema");
        try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(Files.newOutputStream(dest))))) {
            out.writeInt(0x53505231); out.writeInt(lines.size()-1);
            Path cached=null;
            BufferedImage image=null;
            for(int i=1;i<lines.size();i++) {
                String[] row=lines.get(i).split("\t",-1);
                if(row.length!=9 || !row[0].matches("[A-Za-z0-9._-]+")) throw new IOException("Invalid row");
                Path file=source.getParent().resolve(row[1]).normalize();
                if(!file.equals(cached)) {
                    image=ImageIO.read(file.toFile());
                    if(image==null) throw new IOException("Unsupported image");
                    cached=file;
                }
                int ax=Integer.parseInt(row[2]), ay=Integer.parseInt(row[3]);
                int bx=Integer.parseInt(row[4]), by=Integer.parseInt(row[5]);
                int width=Integer.parseInt(row[6]), height=Integer.parseInt(row[7]);
                if(width<=0 || height<=0 || Math.min(ax,bx)<0 || Math.min(ay,by)<0
                    || (long)Math.max(ax,bx)+width>image.getWidth() || (long)Math.max(ay,by)+height>image.getHeight())
                    throw new IOException("Out of bounds at row "+i);
                out.writeInt(i); out.writeUTF(row[0]);
                double nx=(ax+(double)bx)*.5, ny=(ay+(double)by)*.5;
                frame(out,image,nx,ny,width,height,320);
                frame(out,image,nx,ny,width,height,96);
            }
        }
    }
}
