package dev.stillpoint.camera;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class SubjectTrackTest {
    private static final int N = 100;
    private static final Coach.Subject CAT = new Coach.Subject("Animals", .25f,.2f,.65f,.7f);

    private int[] pattern(int dx) {
        int[] frame = new int[N * N];
        Arrays.fill(frame, 0xff343434);
        for (int y=20; y<70; y++) for (int x=25; x<65; x++) {
            int v = ((x/5 + y/6) % 3) * 95;
            frame[y*N+x+dx] = 0xff000000 | v * 0x010101;
        }
        return frame;
    }

    @Test public void followsMotionAndDropsAtCut() {
        SubjectTrack track = new SubjectTrack();
        track.start(CAT, N, N, pattern(0), 20);
        Coach.Subject moved = track.follow(N, N, pattern(4), 320);
        assertNotNull(moved);
        assertEquals(.29f, moved.left, .017f);
        int[] cut = new int[N*N]; Arrays.fill(cut, 0xff00ee00);
        assertNull(track.follow(N, N, cut, 520));
        assertNull(track.follow(N, N, pattern(4), 720));
    }

    @Test public void staticPatchExpiresAndFlatPatchesAreRejected() {
        SubjectTrack track = new SubjectTrack();
        track.start(CAT,N,N,pattern(0),10);
        assertNotNull(track.follow(N,N,pattern(0),200));
        assertNull(track.follow(N,N,pattern(0),2200));
        track.start(CAT,N,N,new int[N*N],2300);
        assertNull(track.follow(N,N,new int[N*N],2350));
    }
}
