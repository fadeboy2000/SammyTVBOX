package lab.screentest;
import android.app.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import android.accessibilityservice.AccessibilityServiceInfo;
public class Probe extends Instrumentation {
 String action;
 UiAutomation ui;
 static final String pkg="com.fongmi.android.tv";
 Bundle out=new Bundle();
 public void onCreate(Bundle b){super.onCreate(b);action=b.getString("op");start();}
 AccessibilityNodeInfo node(String key){
  AccessibilityNodeInfo root=ui.getRootInActiveWindow();
  if(root==null || !pkg.contentEquals(String.valueOf(root.getPackageName())))return null;
  boolean title=key.startsWith("txt");
  for(AccessibilityNodeInfo a:title?root.findAccessibilityNodeInfosByText(key.substring(3).replace('_',' ')):root.findAccessibilityNodeInfosByViewId(pkg+":id/"+key)){
   if(!a.isVisibleToUser())continue;
   if(title && !String.valueOf(a.getText()).contains(key.substring(3).replace('_',' ')))continue;
   if(key.equals("player") && (!a.isClickable() || !String.valueOf(a.getClassName()).endsWith("TextView")))continue;
   return a;
  }
  return null;
 }
 boolean click(String k){
  AccessibilityNodeInfo a=node(k);
  for(int i=0;a!=null && i<6;i++,a=a.getParent())if(a.isClickable())return a.performAction(AccessibilityNodeInfo.ACTION_CLICK);
  return false;
 }
 void key(int code){
  long t=SystemClock.uptimeMillis();
  for(int i=0;i<2;i++)ui.injectInputEvent(new KeyEvent(t,SystemClock.uptimeMillis(),i,code,0),true);
  SystemClock.sleep(420);
 }
 void snapshot(){
  AccessibilityNodeInfo a=node("decode"),p=node("player");
  String d=a==null?"":String.valueOf(a.getText()).toLowerCase();
  String e=p==null?"":String.valueOf(p.getText()).toLowerCase();
  out.putString("dec",d.contains("軟")||d.contains("软")||d.contains("soft")?"soft":d.contains("硬")||d.contains("hard")?"hard":"unknown");
  out.putString("eng",e.contains("exo")?"exo":e.contains("mpv")?"mpv":"unknown");
 }
 void runProbe(){
  ui=getUiAutomation();
  AccessibilityServiceInfo s=ui.getServiceInfo();
  s.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS|AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
  ui.setServiceInfo(s);SystemClock.sleep(200);
  if(action.startsWith("bar")){
   if(node("decode")==null && node("keep")!=null){click("video");SystemClock.sleep(700);}
   if(node("decode")==null)key(20);
   if(node("decode")==null && node("player")==null)key(82);
   for(int i=0;i<9 && node("decode")==null;i++)key(22);
   snapshot();
   if(action.equals("bar_decode"))out.putBoolean("acted",click("decode"));
   if(action.equals("bar_mpv")||action.equals("bar_exo")){
    boolean ok=click("player");SystemClock.sleep(600);
    out.putBoolean("acted",ok && click(action.substring(4)));
   }
  }else if(action.startsWith("pick")){
   String name="txt"+action.substring(4);
   boolean ok=click(name);
   if(!ok){
    key(19);key(19);
    for(int i=0;i<3&&!ok;i++){
     ok=click(name);
     if(!ok && i<2)key(20);
    }
   }
   out.putBoolean("acted",ok);
  }else if(action.equals("type")){
   AccessibilityNodeInfo a=node("keyword");
   if(a==null)return;
   a.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
   Bundle b=new Bundle();b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"Lab");
   out.putBoolean("acted",a.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,b));SystemClock.sleep(300);AccessibilityNodeInfo grid=node("keyboard");
   if(grid!=null && grid.getChildCount()>=6){
    AccessibilityNodeInfo search=grid.getChild(4);
    out.putBoolean("submit",search!=null && search.performAction(AccessibilityNodeInfo.ACTION_CLICK));
   }
  }else out.putBoolean("acted",click(action));
 }
 public void onStart(){
  try{runProbe();out.putBoolean("ran",true);}
  catch(Throwable t){out.putBoolean("ran",false);}
  finish(Activity.RESULT_OK,out);
 }
}
