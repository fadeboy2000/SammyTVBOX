"""Run on a fresh, disposable API 30 AVD only. No raw screenshots or logs leave the runner."""
import collections,io,json,re,subprocess,sys,time,threading,xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image,ImageChops,ImageStat
from station import serve,ROOT,MEDIA,STATS
pkg='com.fongmi.android.tv'
folder='/sdcard/Android/data/'+pkg+'/files'
out=Path('result');out.mkdir(exist_ok=True)
t0=time.monotonic()
def now():return round(time.monotonic()-t0,2)
def adb(*args,timeout=12,raw=False):
 try:
  r=subprocess.run(['adb',*args],capture_output=True,timeout=timeout)
  return r.stdout if raw else r.stdout.decode(errors='replace').strip()
 except subprocess.TimeoutExpired:
  return b'' if raw else ''
def sh(s):return adb('shell',s)
def key(k):sh('input keyevent '+str(k))
def num(s,rx):
 m=re.search(rx,s);return int(m[1]) if m else None
def focus():
 s=sh('dumpsys activity activities | grep -E "ResumedActivity|topResumedActivity"')
 if pkg not in s:s=sh('dumpsys window | grep -E "mCurrentFocus|mFocusedApp"')
 for name in ('VideoActivity','HomeActivity','HistoryActivity','LiveActivity','SettingActivity','CollectActivity'):
  if pkg in s and name in s:return name
 return 'app' if pkg in s else 'away'
def samples():
 while not stop.is_set():
  row={'s':now(),'avail_kib':num(sh('cat /proc/meminfo'),r'MemAvailable:\s+(\d+)')}
  for suffix in ['','site','spider','retry','web']:
   proc=pkg+(':'+suffix if suffix else '')
   pid=sh('pidof '+proc).split()
   if not pid or not pid[0].isdigit():continue
   mem=sh('dumpsys meminfo '+pid[0])
   row[suffix or 'main']={'pid':int(pid[0]),'pss_kib':num(mem,r'TOTAL PSS:\s+(\d+)'),'native_kib':num(mem,r'Native Heap:\s+(\d+)'),'java_kib':num(mem,r'Java Heap:\s+(\d+)'),'graphics_kib':num(mem,r'Graphics:\s+(\d+)'),'threads':num(sh('cat /proc/'+pid[0]+'/status'),r'Threads:\s+(\d+)')}
  stats.append(row);stop.wait(globals().get("sample_gap",4))
def screen():
 try:
  im=Image.open(io.BytesIO(adb('exec-out','screencap','-p',raw=True))).convert('RGB').resize((160,90))
  return im.crop((12,14,148,70))
 except Exception:return None
def visual(label):
 # Indicators, not proof of audio, hardware decoding or correct titles.
 frames=[]
 for k in range(3):
  if k:time.sleep(.85)
  im=screen()
  if im is not None:frames.append(im)
 deltas=[round(sum(ImageStat.Stat(ImageChops.difference(a,b)).mean)/3,2) for a,b in zip(frames,frames[1:])]
 saturation=[round(sum(max(p)-min(p)>125 for p in im.getdata())/(im.width*im.height),3) for im in frames]
 active=focus()
 r={'s':now(),'case':label,'top':active,'delta':deltas,'colour':saturation,'pattern_motion':active=='VideoActivity' and len(frames)==3 and min(saturation)>.14 and min(deltas)>.18}
 tests.append(r);save();return r
def index_ui(xml):
 ui={}
 for v in ET.fromstring(xml).iter('node'):
  if v.get('package')!=pkg:continue
  k=v.get('resource-id','').split('/')[-1]
  # The surface widget and the engine action share id/player. Don't tap the surface.
  if k=='player' and not (v.get('class','').endswith('TextView') and v.get('clickable')=='true'):
   k='player_surface'
  if k:ui[k]=v
 return ui
def dump():
 s=sh('uiautomator dump /sdcard/boxlab.xml >/dev/null && cat /sdcard/boxlab.xml')
 try:return index_ui(s)
 except ET.ParseError:return {}
def tap(node):
 if node is None:return False
 b=list(map(int,re.findall(r'\d+',node.get('bounds',''))))
 if len(b)!=4:return False
 sh('input tap %d %d'%((b[0]+b[2])//2,(b[1]+b[3])//2));return True
def controls():
 ui={}
 for k in (20,82,20):
  key(k);ui=dump()
  report.setdefault('ui_signals',[]).append(sorted(set(ui)&set(['decode','player','exo','mpv','video','row2','opening','speed','next','prev'])))
  if 'decode' in ui:return ui
 return ui
def decode(ui):
 v=ui.get('decode')
 if v is None:return 'unseen'
 s=v.get('text','')
 return 'soft' if '軟' in s or '软' in s or 'soft' in s.lower() else 'hard' if '硬' in s or 'hard' in s.lower() else 'unknown'
def save():
 report['elapsed_s']=now();report['requests']=dict(STATS)
 (out/'stats.json').write_text(json.dumps(report,indent=1))
def launch():
 sh('am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n '+pkg+'/.LauncherJapan')
def send(url):
 sh('am start -W -n '+pkg+'/.ui.activity.HomeActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '+url)
def reset():
 sh('am force-stop '+pkg);time.sleep(.8)
def op(mode,seconds):
 reset()
 sh('setprop debug.sammytv.stress "O|'+mode+'|0|6"')
 report.setdefault('driver_prop',{})[mode]=sh('getprop debug.sammytv.stress')=='O|'+mode+'|0|6'
 launch()
 deadline=time.monotonic()+seconds
 while time.monotonic()<deadline:
  time.sleep(5)
  data=sh('tail -n 15 '+folder+'/stress.jsonl 2>/dev/null')
  if '"kind":"'+mode+'"' in data and any(('"kind":"'+mode+'"') in x and '"ev":"end"' in x for x in data.splitlines()):break
  if not sh('pidof '+pkg):break
  if STATS['config']==0 and time.monotonic()>deadline-seconds+45:break
 visual('ops_'+mode)
 counters=collections.Counter()
 for line in sh('tail -n 300 '+folder+'/stress.jsonl').splitlines():
  try:r=json.loads(line)
  except ValueError:continue
  if r.get('ev')=='error':counters['driver_error']+=1
  if r.get('ev')=='depot':counters['loaded_sites']=r.get('sites',0)
  if r.get('kind')!=mode:continue
  counters[r.get('ev','?')]+=1
  if r.get('ev')!='end':continue
  counters['empty_selection']+=int(r.get('played') is False and not r.get('tried'))
  counters['attempts']+=len(r.get('tried',[]))
  counters['position_advanced']+=int(r.get('played') is True)
  counters['issues']+=len(r.get('issues',[]))
  counters['exceptions']+=int('exception' in r)
 report['operation'][mode]=dict(counters)
 save()
def prepare():
 if not sh('getprop ro.kernel.qemu')=='1':raise SystemExit('Disposable emulator only')
 report['api']=sh('getprop ro.build.version.sdk')
 report['abi']=sh('getprop ro.product.cpu.abilist')
 report['guest_cores']=sh('cat /sys/devices/system/cpu/online')
 report['total_kib']=num(sh('cat /proc/meminfo'),r'MemTotal:\s+(\d+)')
 report['screen']=sh('wm size');report['heaplimit']=sh('getprop dalvik.vm.heapgrowthlimit')
 save()
 if not re.fullmatch(r'sdk_gphone.*|.*Emulator.*|Android SDK built for.*',sh('getprop ro.product.model')) and 'emulator' not in sh('getprop ro.build.fingerprint') and not sh('getprop ro.build.fingerprint').startswith('generic'):raise SystemExit('Unrecognized emulator')
 if 'armeabi-v7a' not in report['abi']:raise SystemExit('Image lacks ARMv7 translation')
 if report['api']=='30':
  adb('root');adb('wait-for-device');time.sleep(3)
 res=adb('install','-r','-g','tv.apk',timeout=90)
 report['installed']='Success' in res
 report['install_error']=re.findall('INSTALL_[A-Z_]+',res)
 save()
 if not report['installed']:raise SystemExit('Official armeabi-v7a build not installed')
 info=sh('dumpsys package '+pkg)
 report['version']=num(info,r'versionCode=(\d+)');report['armv7']='primaryCpuAbi=armeabi-v7a' in info
 if not report["armv7"] or report["version"]!=10201:raise SystemExit("Wrong APK")
 sh('appops set '+pkg+' MANAGE_EXTERNAL_STORAGE allow')
 sh('settings put secure immersive_mode_confirmations confirmed')
 sh('setprop debug.sammytv.noauto 1')
 launch();time.sleep(6);reset()
 sh('mkdir -p '+folder)
 plan=json.dumps({'words':['Lab','Lab 1','Lab 2'],'depots':[{'name':'BoxLab','url':ROOT+'/config.json'}]})
 Path('search.json').write_text(plan)
 adb('push','search.json',folder+'/search.json')
 sh("run-as "+pkg+" sh -c 'mkdir -p files; cp "+folder+"/search.json files/search.json'")
 if report['api']=='30':
  uid=sh('stat -c %u /data/data/'+pkg)
  if uid.isdigit() and int(uid)>=10000:
   sh('mkdir -p /data/data/'+pkg+'/files && cat '+folder+'/search.json > /data/data/'+pkg+'/files/search.json')
   sh('restorecon /data/data/'+pkg+'/files/search.json')
   sh('chown -R '+uid+' /data/media/0/Android/data/'+pkg)
   sh('chown '+uid+' /data/data/'+pkg+'/files/search.json 2>/dev/null || true')
   sh('chmod 644 /data/media/0/Android/data/'+pkg+'/files/search.json')
 report['plan_readback']=sh('cat /data/data/'+pkg+'/files/search.json')==plan
 monitor.start();launch();time.sleep(6)
 report['initial']=focus();save()
def experiment():
 prepare()
 for idx,name in enumerate(MEDIA):
  if idx:reset();launch();time.sleep(3)
  send(ROOT+'/'+name);time.sleep(7)
  base=visual('open_'+name)
  # Keep SEND and VIEW independent, even if the foreground detector is inconclusive.
  if idx==0 and base['top']=='VideoActivity':
   ui=controls()
   if 'decode' not in ui:
    if 'row2' in ui:
     sh('input tap 340 220')
    else:
     key(4)
     send(ROOT+'/'+name);time.sleep(6)
    time.sleep(1);ui=controls()
   report['decoder']={'before':decode(ui),'tapped':tap(ui.get('decode'))}
   time.sleep(6);visual('after_decode')
   ui=controls();report['decoder']['after']=decode(ui)
   if tap(ui.get('player')):
    time.sleep(.4);choices=dump()
    report['mpv_selected_action']=tap(choices.get('mpv'));time.sleep(6);visual('after_engine_action')
    ui=controls()
    e=ui.get('player')
    report['mpv_label']=e is not None and 'mpv' in e.get('text','').lower()
   key(85);time.sleep(1);key(85);key(22);key(22);time.sleep(5);visual('media_keys_'+name)
  if idx==1 and base['top']=='VideoActivity':
   key(3);time.sleep(2);report['background']=focus();launch();time.sleep(4);visual('resume_home')
  if idx==2 and base['top']=='VideoActivity':
   key(223);time.sleep(3);key(224);sh('wm dismiss-keyguard');time.sleep(5);visual('resume_screen')
  if focus()=='VideoActivity':
   key(4);key(4);time.sleep(1)
  tests.append({'s':now(),'case':'return_'+name,'top':focus()});save()
  reset();launch();time.sleep(4)
  before=dict(STATS)
  mime='application/vnd.apple.mpegurl' if name.endswith('.m3u8') else 'video/mp4'
  adb('shell','am','start','-W','-a','android.intent.action.VIEW','-n',pkg+'/.ui.activity.HomeActivity','-t',mime,'-d',ROOT+'/'+name)
  time.sleep(7);view=visual('view_'+name)
  view['new_requests']=STATS[name]-before.get(name,0)
  save()
 op('player',180);op('mpv',180)
 report['forced_stops_planned']=True
 report['main_log_counts']={}
 for k in ['FATAL EXCEPTION','ANR in '+pkg,'Fatal signal','OutOfMemoryError']:
  report['main_log_counts'][k]=num(sh('logcat -d -b crash -b main -b system | grep -F -c "'+k+'"'),r'(\d+)')

 sh("setprop debug.sammytv.stress ''")
 report['exit_reason_counts']=dict(collections.Counter(re.findall(r'reason=\d+ \(([A-Z_]+)\)',sh('dumpsys activity exit-info '+pkg))))
 report['complete']=True
if __name__=='__main__':
 serve();stop=threading.Event();monitor=threading.Thread(target=samples,daemon=True)
 tests=[];stats=[];report={'requested_mib':int(sys.argv[1]),'trials':tests,'samples':stats,'operation':{}}
 try:experiment()
 finally:
  stop.set();save()
  print('LAB',json.dumps({k:v for k,v in report.items() if k!='samples'}),flush=True)
 if not any(t.get('pattern_motion') for t in tests) and not any(t.get('position_advanced') for t in report['operation'].values()):raise SystemExit('No playback evidence')

