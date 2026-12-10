package dev.stillpoint.camera;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;

/** Read-only desktop adapter for the authenticated, unmodified v1.1.0 release class. */
public final class Replay {
    private static final String INPUT = "scene_id\tsource_path\tax\tay\tbx\tby\tw\th\tpreferred";
    private static final float COST_TIE = 1e-6f;
    private static final float MIN_OVERLAP = .80f;

    private static final String[] COMMON = {
        "row","scene_id","preferred","subject_mode","first_subject","second_subject","eligible","reason","prediction","credit",
        "neutral_x_px","neutral_y_px","w","h","view_w","view_h","has_target","feature","scene",
        "mean_luma","clipped_fraction","symmetry","side_contrast","vertical_contrast","roll_deg",
        "neutral_anchor_x","neutral_anchor_y","neutral_left","neutral_top","neutral_right","neutral_bottom",
        "natural_x","natural_y","released_anchor_x","released_anchor_y","released_target_x","released_target_y",
        "native_current_cost","native_thirds_cost","native_center_cost","native_goal",
        "native_goal_crop_x_px","native_goal_crop_y_px","native_goal_in_source"
    };

    private static final String[] PER_CANDIDATE = {
        "safe","safety","cost","dx","dy","visible_overlap","anchor_x","anchor_y",
        "room_left","room_top","room_right","room_bottom","room_x","room_y","subject_clipped",
        "center_dist_x","center_dist_y","third_dist_x","third_dist_y","motion_x","motion_y",
        "symmetry_center","side_contrast_dx","vertical_contrast_dy"
    };

    private static final class Access {
        final Class<?> track;
        final Field active;
        final Method cost, third, room, fromBox, findRegion, chooseGoal;
        final Map<String,Field> fields = new LinkedHashMap<>();
        Access() throws ReflectiveOperationException {
            track=Class.forName("dev.stillpoint.camera.Coach$Track");
            active=field(Coach.class,"track");
            cost=Coach.class.getDeclaredMethod("compositionCost",track,float.class,float.class,float.class,float.class);
            third=Coach.class.getDeclaredMethod("thirdOrCenter",float.class,float.class);
            room=Coach.class.getDeclaredMethod("withRoom",float.class,float.class,float.class);
            fromBox=Coach.class.getDeclaredMethod("fromBox",Coach.Subject.class);
            findRegion=Coach.class.getDeclaredMethod("findRegion");
            chooseGoal=Coach.class.getDeclaredMethod("chooseGoal",track,track);
            for (Method method : new Method[]{cost,third,room,fromBox,findRegion,chooseGoal}) {
                method.setAccessible(true);
            }
            for (String name : new String[]{"x","y","top","bottom","left","right","goalX","goalY"})
                fields.put(name,field(track,name));
            for (String name : new String[]{"mean","symmetry","sideContrast","verticalContrast"})
                fields.put(name,field(Coach.class,name));
        }
        private static Field field(Class<?> c,String name) throws ReflectiveOperationException {
            Field f=c.getDeclaredField(name); f.setAccessible(true); return f;
        }
        float value(Object o,String name) throws IllegalAccessException { return fields.get(name).getFloat(o); }
        float third(float x,float previous) throws ReflectiveOperationException { return (float)third.invoke(null,x,previous); }
        float room(float x,float leading,float trailing) throws ReflectiveOperationException {
            return (float)room.invoke(null,x,leading,trailing);
        }
        Object rawTrack(Coach coach,Coach.Result result,Coach.Subject subject,Object previous)
                throws ReflectiveOperationException {
            // Only called for confirmed region/subject targets. Those results require two sightings,
            // so the first observation is the previous track accepted by chooseGoal.
            Object raw = result.feature.equals("subject") ? fromBox.invoke(null,subject) : findRegion.invoke(coach);
            if (raw == null || previous == null) throw new IllegalStateException("Confirmed track unavailable");
            chooseGoal.invoke(coach,raw,previous);
            if (value(raw,"goalX") != result.targetX || value(raw,"goalY") != result.targetY)
                throw new IllegalStateException("Reconstructed goal differs from actual Coach result");
            return raw;
        }
        float cost(Coach coach,Object t,float x,float y,float naturalX,float naturalY) throws ReflectiveOperationException {
            return (float)cost.invoke(coach,t,x,y,naturalX,naturalY);
        }
    }

    private static final class Observation {
        final String sceneId;
        final Coach.Subject box;
        Observation(String[] v) {
            sceneId=v[1];
            if (!Set.of("Portrait","Cars","Food","Animals").contains(v[2]))
                throw new IllegalArgumentException("Unsupported detector class");
            box=new Coach.Subject(v[2],Float.parseFloat(v[3]),Float.parseFloat(v[4]),Float.parseFloat(v[5]),Float.parseFloat(v[6]));
            if (!(box.left>=0 && box.top>=0 && box.right<=1 && box.bottom<=1
                    && box.right>box.left && box.bottom>box.top)) throw new IllegalArgumentException("Invalid subject bounds");
        }
    }
    private static Map<Integer,Observation> readBoxes(Path path) throws IOException {
        Map<Integer,Observation> boxes=new HashMap<>();
        try (BufferedReader r=Files.newBufferedReader(path,StandardCharsets.UTF_8)) {
            if (!"row\tscene_id\tscene\tleft\ttop\tright\tbottom".equals(r.readLine()))
                throw new IllegalArgumentException("Unexpected detector TSV header");
            String line;
            while ((line=r.readLine())!=null) {
                String[] v=line.split("\t",-1);
                if (v.length!=7) throw new IllegalArgumentException("Malformed detector row");
                int id=Integer.parseInt(v[0]);
                if (id<1 || boxes.put(id,new Observation(v))!=null)
                    throw new IllegalArgumentException("Duplicate or invalid detector row "+id);
            }
        }
        return boxes;
    }
    private final Map<Integer,Observation> boxes, tracks;
    private final Set<Integer> usedBoxes = new HashSet<>(), usedTracks=new HashSet<>();
    private final Access api;
    private final Map<String,Integer> reasons = new LinkedHashMap<>();
    private long count,eligibleCount;
    private double allCredit,eligibleCredit;
    private Path lastFile;
    private BufferedImage lastImage;

    private Replay(Map<Integer,Observation> boxes,Map<Integer,Observation> tracks) throws ReflectiveOperationException {
        this.boxes=boxes; this.tracks=tracks;
        api=new Access();
    }

    private static final class Pair {
        final String scene,preferred;
        final Path path;
        final int ax,ay,bx,by,w,h;
        final double nx,ny;
        Pair(String line,Path dataDir,int number) {
            String[] v=line.split("\t",-1);
            if (v.length!=9 || v[0].isEmpty() || v[1].isEmpty()
                    || !(v[8].equals("A") || v[8].equals("B")))
                throw new IllegalArgumentException("Malformed pair on TSV line "+number);
            scene=v[0]; preferred=v[8]; path=dataDir.resolve(v[1]).normalize();
            ax=Integer.parseInt(v[2]); ay=Integer.parseInt(v[3]); bx=Integer.parseInt(v[4]);
            by=Integer.parseInt(v[5]); w=Integer.parseInt(v[6]); h=Integer.parseInt(v[7]);
            nx=((double)ax+bx)*.5; ny=((double)ay+by)*.5;
        }
        boolean valid(BufferedImage image) {
            return w>0 && h>0 && Math.min(ax,bx)>=0 && Math.min(ay,by)>=0
                    && (long)Math.max(ax,bx)+w<=image.getWidth() && (long)Math.max(ay,by)+h<=image.getHeight();
        }
    }

    private static final class Neutral {
        final int w,h;
        final int[] rgb;
        Neutral(Pair p,BufferedImage src,int side) {
            float scale=Math.min(1,(float)side/Math.max(p.w,p.h));
            w=Math.max(1,Math.round(p.w*scale)); h=Math.max(1,Math.round(p.h*scale));
            rgb=new int[w*h];
            for (int y=0;y<h;y++) {
                int sy=(int)Math.floor(p.ny+(y+.5)*p.h/h);
                for (int x=0;x<w;x++) {
                    int sx=(int)Math.floor(p.nx+(x+.5)*p.w/w);
                    rgb[y*w+x]=src.getRGB(sx,sy);
                }
            }
        }
        Neutral(Neutral src,int side) {
            float scale=Math.min(1,(float)side/Math.max(src.w,src.h));
            w=Math.max(1,Math.round(src.w*scale)); h=Math.max(1,Math.round(src.h*scale));
            rgb=new int[w*h];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++)
                rgb[y*w+x]=src.rgb[((2*y+1)*src.h/(2*h))*src.w+(2*x+1)*src.w/(2*w)];
        }
    }

    private BufferedImage image(Path path) throws IOException {
        if (!path.equals(lastFile)) {
            lastImage=ImageIO.read(path.toFile());
            if (lastImage==null) throw new IOException("Unsupported image type at "+path);
            lastFile=path;
        }
        return lastImage;
    }

    private static final class Geometry {
        final float x,y,l,t,r,b,idealX,idealY,centerX;
        Geometry(Access a,Object track,float priorX,float priorY,boolean portrait) throws ReflectiveOperationException {
            x=a.value(track,"x"); y=a.value(track,"y");
            l=a.value(track,"left"); t=a.value(track,"top"); r=a.value(track,"right"); b=a.value(track,"bottom");
            idealX=a.room(a.third(x,priorX),x-l,r-x); idealY=a.room(portrait?1f/3f:a.third(y,priorY),y-t,b-y);
            centerX=a.room(.5f,x-l,r-x);
        }
    }

    private static float nearestThirdDistance(float x) {
        return Math.min(Math.abs(x-1f/3f),Math.abs(x-2f/3f));
    }

    private static void put(Map<String,Object> row,String keys,Object... values) {
        String[] names=keys.split(" ");
        if (names.length!=values.length) throw new IllegalArgumentException("Field/value mismatch for "+keys);
        for (int i=0;i<names.length;i++) row.put(names[i],values[i]);
    }
    private static String nativeGoal(Coach.Result result,Geometry g) {
        if (Math.abs(result.targetX-g.x)<1e-6f && Math.abs(result.targetY-g.y)<1e-6f) return "stay";
        if (Math.abs(result.targetX-g.idealX)<1e-6f && Math.abs(result.targetY-g.idealY)<1e-6f) return "third_or_center";
        if (Math.abs(result.targetX-g.centerX)<1e-6f && Math.abs(result.targetY-g.idealY)<1e-6f) return "center";
        return "retained_previous";
    }
    private Map<String,Object> candidate(Coach coach,Object track,Geometry g,Pair p,int cropX,int cropY)
            throws ReflectiveOperationException {
        Map<String,Object> c=new LinkedHashMap<>();
        float dx=(float)((p.nx-cropX)/p.w), dy=(float)((p.ny-cropY)/p.h);
        float x=g.x+dx,y=g.y+dy;
        float left=g.l+dx,top=g.t+dy,right=1-(g.r+dx),bottom=1-(g.b+dy);
        float visibleW=Math.max(0,Math.min(1,g.r+dx)-Math.max(0,g.l+dx));
        float visibleH=Math.max(0,Math.min(1,g.b+dy)-Math.max(0,g.t+dy));
        float lost=Math.max(0,1-visibleW*visibleH/((g.r-g.l)*(g.b-g.t)));
        float overlap=Math.max(0,1-Math.abs(dx))*Math.max(0,1-Math.abs(dy));
        float symmetry=api.value(coach,"symmetry"), side=api.value(coach,"sideContrast");
        float vertical=api.value(coach,"verticalContrast");
        String safety="ok";
        if (overlap<MIN_OVERLAP) safety="excess_unseen_area";
        else if (left<0 || top<0 || right<0 || bottom<0) safety="clips_region";
        // Preserve the original release's withRoom margin, but allow an existing tight frame
        // to be kept or improved. A region touching the edge is not proof of a whole object.
        else if (Math.min(left,right)+1e-6f < Math.min(Math.min(g.l,1-g.r),Math.min(.065f,(1-g.r+g.l)*.5f))
                || Math.min(top,bottom)+1e-6f < Math.min(Math.min(g.t,1-g.b),Math.min(.065f,(1-g.b+g.t)*.5f)))
            safety="worsens_tight_clearance";
        put(c,"safe safety cost dx dy visible_overlap anchor_x anchor_y",safety.equals("ok")?1:0,safety,
                api.cost(coach,track,x,y,g.idealX,g.idealY),dx,dy,overlap,x,y);
        put(c,"room_left room_top room_right room_bottom room_x room_y subject_clipped",
                left,top,right,bottom,Math.min(left,right),Math.min(top,bottom),lost);
        put(c,"center_dist_x center_dist_y third_dist_x third_dist_y motion_x motion_y",
                Math.abs(x-.5f),Math.abs(y-.5f),nearestThirdDistance(x),nearestThirdDistance(y),Math.abs(dx),Math.abs(dy));
        put(c,"symmetry_center side_contrast_dx vertical_contrast_dy",symmetry*Math.abs(x-.5f),side*dx,vertical*dy);
        return c;
    }

    private void experiment(Map<String,Object> row,Pair p,BufferedImage src,Coach.Subject firstBox,Coach.Subject secondBox) throws ReflectiveOperationException {
        if (!p.valid(src)) { row.put("reason","out_of_bounds"); return; }
        if (p.ax==p.bx && p.ay==p.by) { row.put("reason","identical_crop"); return; }
        Neutral f=new Neutral(p,src,96);
        Neutral first=boxes==null?f:new Neutral(new Neutral(p,src,320),96);
        Coach coach=new Coach();
        // One detector frame and a separately revalidated tracking frame for the same neutral scene.
        coach.update(first.w,first.h,first.rgb,1000L,firstBox);
        Object previous=api.active.get(coach);
        float previousX=previous==null?0:api.value(previous,"goalX");
        float previousY=previous==null?0:api.value(previous,"goalY");
        Coach.Result result=coach.update(f.w,f.h,f.rgb,1220L,secondBox);
        put(row,"view_w view_h has_target feature scene mean_luma clipped_fraction symmetry side_contrast vertical_contrast roll_deg",
                f.w,f.h,result.hasTarget?1:0,result.feature,result.scene,api.value(coach,"mean"),result.clippedFraction,
                api.value(coach,"symmetry"),api.value(coach,"sideContrast"),api.value(coach,"verticalContrast"),result.rollDegrees);
        if (!result.hasTarget) { row.put("reason","no_stable_anchor"); return; }
        put(row,"released_anchor_x released_anchor_y released_target_x released_target_y",
                result.anchorX,result.anchorY,result.targetX,result.targetY);
        if (!result.feature.equals("region") && !result.feature.equals("subject")) { row.put("reason","non_translation_cost_path"); return; }

        Object track=api.rawTrack(coach,result,secondBox,previous);
        Geometry g=new Geometry(api,track,previousX,previousY,result.feature.equals("subject") && secondBox!=null && "Portrait".equals(secondBox.scene));
        double nativeCropX=p.nx+(result.anchorX-result.targetX)*p.w, nativeCropY=p.ny+(result.anchorY-result.targetY)*p.h;
        boolean inSource=nativeCropX>=0 && nativeCropY>=0 && nativeCropX+p.w<=src.getWidth() && nativeCropY+p.h<=src.getHeight();
        put(row,"neutral_anchor_x neutral_anchor_y neutral_left neutral_top neutral_right neutral_bottom natural_x natural_y",
                g.x,g.y,g.l,g.t,g.r,g.b,g.idealX,g.idealY);
        put(row,"native_current_cost native_thirds_cost native_center_cost native_goal native_goal_crop_x_px native_goal_crop_y_px native_goal_in_source",
                api.cost(coach,track,g.x,g.y,g.idealX,g.idealY),api.cost(coach,track,g.idealX,g.idealY,g.idealX,g.idealY),
                api.cost(coach,track,g.centerX,g.idealY,g.idealX,g.idealY),nativeGoal(result,g),nativeCropX,nativeCropY,inSource?1:0);
        Map<String,Object> a=candidate(coach,track,g,p,p.ax,p.ay), b=candidate(coach,track,g,p,p.bx,p.by);
        a.forEach((k,v)->row.put("a_"+k,v)); b.forEach((k,v)->row.put("b_"+k,v));
        if (!a.get("safe").equals(1) || !b.get("safe").equals(1)) {
            row.put("reason","safety_gate"); return;
        }
        float delta=(float)a.get("cost")-(float)b.get("cost");
        String choice=Math.abs(delta)<=COST_TIE?"tie":delta<0?"A":"B";
        put(row,"eligible reason prediction credit",1,"eligible",choice,choice.equals("tie")?.5:choice.equals(p.preferred)?1.:0.);
    }

    private void run(Path input,Path output) throws Exception {
        if (input.toAbsolutePath().normalize().equals(output.toAbsolutePath().normalize())
                || (Files.exists(output) && Files.isSameFile(input,output)))
            throw new IllegalArgumentException("Separate input and output paths required");
        List<String> columns=new ArrayList<>(List.of(COMMON));
        for (String prefix : new String[]{"a_","b_"}) for (String k:PER_CANDIDATE) columns.add(prefix+k);
        Path tmp=Files.createTempFile(output.toAbsolutePath().getParent(),".release-replay-", ".tsv");
        try {
            writeRows(input,tmp,columns);
            if ((boxes!=null && usedBoxes.size()!=boxes.size()) || (tracks!=null && usedTracks.size()!=tracks.size()))
                throw new IllegalArgumentException("Detector table has rows unmatched by this exact pair manifest");
            Files.move(tmp,output,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
        System.err.println("Pairs "+count+", eligible "+eligibleCount+", coverage "+rate(eligibleCount,count));
        System.err.println("All-pairs credit "+rate(allCredit,count)+", eligible-only credit "+rate(eligibleCredit,eligibleCount));
        System.err.println("Reasons "+reasons);
    }

    private void writeRows(Path input,Path output,List<String> columns) throws Exception {
        try (BufferedReader reader=Files.newBufferedReader(input,StandardCharsets.UTF_8);
             BufferedWriter writer=Files.newBufferedWriter(output,StandardCharsets.UTF_8)) {
            if (!INPUT.equals(reader.readLine())) throw new IllegalArgumentException("Expected TSV header: "+INPUT);
            writer.write(String.join("\t",columns)); writer.newLine();
            String line;
            int number=1;
            while ((line=reader.readLine())!=null) {
                number++;
                Pair p=new Pair(line,input.toAbsolutePath().getParent(),number);
                Map<String,Object> row=new LinkedHashMap<>();
                put(row,"row scene_id preferred eligible reason prediction credit neutral_x_px neutral_y_px w h",
                        number-1,p.scene,p.preferred,0,"unassessed","tie",.5,p.nx,p.ny,p.w,p.h);
                put(row,"a_safe b_safe a_safety b_safety",0,0,"unassessed","unassessed");
                // Files that can't be decoded indicate a problem in the benchmark, not a tie.
                Observation obs=boxes==null?null:boxes.get(number-1);
                if (obs!=null) {
                    if (!obs.sceneId.equals(p.scene)) throw new IllegalArgumentException("Mismatched scene ID at row "+(number-1));
                    usedBoxes.add(number-1);
                }
                Observation follow=tracks==null?null:tracks.get(number-1);
                if(follow!=null) {
                    if(!follow.sceneId.equals(p.scene) || obs==null) throw new IllegalArgumentException("Unmatched tracked row "+(number-1));
                    usedTracks.add(number-1);
                }
                row.put("subject_mode",boxes==null?"saliency_only":"detector_assisted");
                row.put("first_subject",obs==null?"":obs.box.scene);
                row.put("second_subject",follow==null?"":follow.box.scene);
                experiment(row,p,image(p.path),obs==null?null:obs.box,follow==null?null:follow.box);
                count++;
                double credit=(double)row.get("credit");
                allCredit+=credit;
                if (row.get("eligible").equals(1)) { eligibleCount++; eligibleCredit+=credit; }
                reasons.merge(row.get("reason").toString(),1,Integer::sum);
                for (int i=0;i<columns.size();i++) {
                    if (i>0) writer.write('\t');
                    Object v=row.get(columns.get(i)); if (v!=null) writer.write(v.toString());
                }
                writer.newLine();
            }
        }
    }

    private static String rate(double n,long d) { return d>0?Double.toString(n/d):"undefined"; }

    public static void main(String[] args) throws Exception {
        if (!(args.length==2 || (args.length==6 && args[2].equals("--subjects") && args[4].equals("--tracks"))))
            throw new IllegalArgumentException("Usage: run.sh pairs.tsv scored.tsv [--subjects detector.tsv --tracks tracker.tsv]");
        Map<Integer,Observation> boxes=args.length==6?readBoxes(Path.of(args[3])):null;
        Map<Integer,Observation> tracks=args.length==6?readBoxes(Path.of(args[5])):null;
        new Replay(boxes,tracks).run(Path.of(args[0]),Path.of(args[1]));
    }
}
