package dev.stillpoint.camera;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.zip.GZIPInputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Runs the pinned production detector and template tracker against a private stream of samples. */
@RunWith(AndroidJUnit4.class)
public final class DetectorReplayTest {
    static final class Frame {
        final int w,h;
        final int[] rgb;
        Frame(DataInputStream in, int maxSide) throws IOException {
            w=in.readInt(); h=in.readInt();
            if(w<1 || h<1 || Math.max(w,h)>maxSide) throw new IOException("Unrecognized sample size");
            byte[] bytes=new byte[w*h*3];
            in.readFully(bytes);
            rgb=new int[w*h];
            for(int i=0;i<rgb.length;i++)
                rgb[i]=0xff000000 | ((bytes[i*3]&255)<<16) | ((bytes[i*3+1]&255)<<8) | (bytes[i*3+2]&255);
        }
    }
    static void output(PrintWriter out, int row, String sid, Coach.Subject b) {
        if(b!=null) out.println(row+"\t"+sid+"\t"+b.scene+"\t"+b.left+"\t"+b.top+"\t"+b.right+"\t"+b.bottom);
    }
    @Test public void replay() throws Exception {
        Context ctx=InstrumentationRegistry.getInstrumentation().getTargetContext();
        File root=ctx.getFilesDir();
        final String header="row\tscene_id\tscene\tleft\ttop\tright\tbottom";
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(
                    new FileInputStream(new File(root,"replay.bin.gz")))));
                PrintWriter det=new PrintWriter(new File(root,"detections.tsv"),"UTF-8");
                PrintWriter trk=new PrintWriter(new File(root,"tracks.tsv"),"UTF-8");
                SubjectDetector detector=new SubjectDetector(ctx)) {
            assertEquals(0x53505231,in.readInt());
            int rows=in.readInt(); assertTrue(rows>0 && rows<10000);
            det.println(header); trk.println(header);
            for(int i=1;i<=rows;i++) {
                assertEquals(i,in.readInt());
                String sid=in.readUTF();
                Frame high=new Frame(in,320), low=new Frame(in,96);
                detector.reset();
                Coach.Subject first=detector.detect(high.w,high.h,high.rgb);
                Coach.Subject second=detector.track(low.w,low.h,low.rgb);
                output(det,i,sid,first); output(trk,i,sid,second);
            }
            assertEquals(-1,in.read());
            assertFalse(det.checkError()); assertFalse(trk.checkError());
        }
    }
}
