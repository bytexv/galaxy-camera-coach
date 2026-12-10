package dev.stillpoint.camera;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class Golden {
    public static void main(String[] args) throws Exception {
        double[] weights=Arrays.stream(Files.readString(Path.of(args[0])).trim().split("\\s+"))
                .mapToDouble(Double::parseDouble).toArray();
        int[] grid=new int[ObservedFeatures.W*ObservedFeatures.H];
        for(int i=0;i<grid.length;i++)grid[i]=(i*17+i/7)%256;
        double[] features=ObservedFeatures.extract(grid);
        for(double value:features)System.out.println(value);
        System.out.println(ObservedFeatures.score(weights,features));
    }
}
