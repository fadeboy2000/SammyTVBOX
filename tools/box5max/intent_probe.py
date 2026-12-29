"""Rebuild only the dispatch methods of 51a43d5. Android, permission and playback effects are counters."""
from pathlib import Path
from subprocess import check_output,run
import tempfile
base='app/src/{}/java/com/fongmi/android/tv/'
def frag(src,file,i,j):
 data=check_output(['git','show','51a43d505ee3fc0218b1ce540341dea3391e7bff:'+base.format(src)+file+'.java'],text=True)
 return '\n'.join(data.splitlines()[i-1:j]).replace('@Nullable ','')+'\n'
a=frag('leanback','ui/activity/HomeActivity',811,825)
b=frag('main','utils/FileChooser',88,95)+frag('main','utils/FileChooser',222,226)
c=frag('leanback','ui/activity/VideoActivity',192,196)
prefix="""import java.util.function.Consumer;
class IntentProbe extends FragmentActivity {
 static int starts, permissions;
 static class ContentResolver{static String SCHEME_CONTENT="content", SCHEME_FILE="file";}
 record Uri(String value){String getScheme(){return value.split(":")[0];}}
 record Intent(String action,String raw){
   static String ACTION_SEND="send",ACTION_VIEW="view",EXTRA_TEXT="text";
   String getAction(){return action;} String getType(){return "video/mp4";}
   Uri getData(){return new Uri(raw);} String getStringExtra(String t){return raw;}
 }
 static class UrlUtil{
   static Uri uri(String s){return new Uri(s);}
   static String path(Uri u){return u.value();}
   static String toLocalUrl(Uri u){return u.value();}
 }
 static class Sniffer{static String getUrl(String s){return s;}}
 static class PermissionUtil{static void requestFile(FragmentActivity a,Consumer<Boolean> cb){permissions++;cb.accept(true);}}
 static class Task{static void execute(Runnable r){r.run();}}
 static class FileChooser {
   static void resolveFileUri(Uri uri,Consumer<Uri> cb){cb.accept(uri);}
"""
suffix="""
   }
   static class VideoActivity {
    static void start(FragmentActivity a,String s){starts++;}
    static void file(FragmentActivity a,Uri s){starts++;}
"""
main="""
 void loadLive(String s){throw new AssertionError();}
 public static void main(String[] args){
  String[] values={"http","https","file","content"};
  for(String key:values)for(String action:new String[]{"send","view"}){
   permissions=0;starts=0;
   new IntentProbe().checkAction(new Intent(action,key+"://host/example.mp4"));
   System.out.println(action+" "+key+" permissions="+permissions+" dispatch="+starts);
  }
 }
}"""
with tempfile.TemporaryDirectory() as d:
 p=Path(d)/'IntentProbe.java'
 for label,src in [('release',a),('candidate',a.replace('PermissionUtil.requestFile(this, allGranted -> checkType(intent));','''String scheme=intent.getData().getScheme();
            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) VideoActivity.push(this, intent.getData().value());
            else PermissionUtil.requestFile(this, allGranted -> checkType(intent));'''))]:
  p.write_text(prefix+b+suffix+c+'\n }\n'+src+main+"\nclass FragmentActivity {}\n")
  print(label,flush=True);run(['java',str(p)],check=True)
