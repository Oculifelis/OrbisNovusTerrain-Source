package com.orbisnovus.terrain.core;
import java.nio.file.*;
public class Prof { public static void main(String[] a) throws Exception {
  Preset p = Preset.parse("alpine", Files.readString(Path.of("presets/alpine.json")));
  PyNoise n = new PyNoise(5);
  for (int rep=0; rep<3; rep++) {
  long t0=System.nanoTime(); double[] h=new double[Tile.GRID*Tile.GRID];
  for (int i=0;i<Tile.GRID;i++) for(int j=0;j<Tile.GRID;j++) h[i*Tile.GRID+j]=Shape.base(n,p,Tile.cellX(rep,j),Tile.cellX(3,i));
  long t1=System.nanoTime();
  Tile.erode(h,Tile.GRID,Tile.GRID,63,p.erosion(),p.k(),p.talus()*4);
  long t2=System.nanoTime();
  double[] f=Tile.priorityFill(h,Tile.GRID,Tile.GRID,63,0);
  long t3=System.nanoTime();
  System.out.printf("base %.1f ms, erode %.1f ms (%d iters), fill %.1f ms%n",(t1-t0)/1e6,(t2-t1)/1e6,p.erosion(),(t3-t2)/1e6);}
}}
