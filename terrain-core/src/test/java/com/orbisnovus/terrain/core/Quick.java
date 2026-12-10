package com.orbisnovus.terrain.core;
public class Quick { public static void main(String[] a){ for (long s: new long[]{7, 0, 20261101L, 5000000000L}) { Pcg64 r=new Pcg64(s); System.out.println(s+" "+r.nextDouble()+" "+r.nextDouble()+" "+r.interval(255)+" "+r.interval(100)); PyNoise n=new PyNoise(s); System.out.println(n.fbm(1.3,-2.7,6,0)+" "+n.ridged(0.4,5.5,7,6)); } } }
