package com.fongmi.android.tv.player.extractor;
import com.fongmi.android.tv.bean.*;
import java.util.List;
import java.util.concurrent.Callable;
public class YouTube implements Source.Extractor {
 public boolean match(android.net.Uri u){return false;} public String fetch(String u){return u;} public void stop(){} public void exit(){}
 public record Parser(String url) implements Callable<List<Episode>> { public static boolean match(String u){return false;} public static Parser get(String u){return new Parser(u);} public List<Episode> call(){return null;} }
}
