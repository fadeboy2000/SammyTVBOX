"""UI driver talks only to a separate instrumentation APK targeting itself."""
import sys,time,re,sqlite3,tempfile,json,subprocess,hashlib
from pathlib import Path
from PIL import Image,ImageChops,ImageStat
import layer,station,run as L
from station import STATS,ROOT
def act(op):
 s=L.adb('shell','am','instrument','-w','-e','op',op,'lab.screentest/.Probe',timeout=22)
 row=dict(re.findall(r'INSTRUMENTATION_RESULT: (ran|acted|dec|eng|submit)=(true|false|soft|hard|unknown|exo|mpv)',s))
 row.update(s=L.now(),op=op)
 L.report['events'].append(row);L.save();print(row,flush=True)
 if row.get('ran')!='true':L.report['flags'].append('probe_failure')
 return row
def home():
 for _ in range(5):
  if L.focus()=='HomeActivity':return
  L.key(4);time.sleep(.7)
 if L.focus()!='HomeActivity':L.launch();time.sleep(3)
def keep():
 with tempfile.TemporaryDirectory() as d:
  for suffix in ['','-wal','-shm']:
   L.adb('pull','/data/data/'+L.pkg+'/databases/tv'+suffix,d+'/tv'+suffix)
  try:
   db=sqlite3.connect(d+'/tv')
   count=db.execute('SELECT COUNT(*) FROM Keep WHERE type=0').fetchone()[0]
   db.close();return count
  except sqlite3.Error:return None
def switch():
 L.reset()
 p='/data/data/'+L.pkg+'/files/source_health.json'
 rows=[dict(name='Box'+name,url=ROOT+'/'+f+'.json',score=96,ok=True,sites=3,time=int(time.time()*1000),origin='Lab',history=[True]) for name,f in [('Alpha','config'),('Beta','alt')]]
 Path('health.json').write_text(json.dumps(rows))
 uid=L.sh('stat -c %u /data/data/'+L.pkg)
 assert uid.isdigit() and int(uid)>=10000
 L.adb('push','health.json',p)
 L.sh('chown '+uid+' '+p+' && restorecon '+p)
 L.launch();time.sleep(8)
 rounds=L.report['rounds']=[]
 for i in range(6):
  home()
  alt=i%2;target='oak' if alt else 'cms'
  before=STATS.copy()
  a=act('switchSource');time.sleep(.8)
  b=act('txtBoxBeta' if alt else 'txtBoxAlpha')
  time.sleep(6)
  row={'depot':target,'config_delta':STATS['config']-before['config'],'catalog_delta':STATS[target+'/0']-before[target+'/0'],'selected':b.get('acted')=='true'}
  rounds.append(row)
  for k in (1,2,0):
   pre=STATS[target+'/'+str(k)]
   act('switchSite');time.sleep(.6);site=act('pick'+station.NAMES[alt][k])
   time.sleep(3)
   row['site'+str(k)]=STATS[target+'/'+str(k)]-pre if site.get('acted')=='true' else -1
   if site.get('acted')!='true':L.key(4);time.sleep(1)
  if not row['selected'] or not row['catalog_delta'] or any(row['site'+str(k)]<1 for k in range(3)):L.report['flags'].append('verify_switch_'+str(i))
  pre=STATS['search']
  act('txt搜尋');time.sleep(1)
  act('type');time.sleep(3)
  row['search_requests']=STATS['search']-pre
  row['results']=L.focus()=='CollectActivity'
  if not row['results'] or not row['search_requests']:L.report['flags'].append('verify_search_'+str(i))
  before=STATS['detail']
  act('txtLab_1');time.sleep(7)
  row['from_results']=L.focus()=='VideoActivity' and row['results']
  if L.focus()!='VideoActivity':
   home();act('txtLab_1');time.sleep(7)
  row['detail']=STATS['detail']-before
  row['moving']=L.visual('vod'+str(i))['pattern_motion']
  if L.focus()=='VideoActivity':
   row['keep']=[keep()]
   for n in range(2):
    if act('keep').get('acted')!='true':
     L.key(4);time.sleep(.9);act('keep')
    time.sleep(1.5);row['keep'].append(keep())
  if not row['moving'] or not row['detail'] or row.get('keep')!=[0,1,0]:L.report['flags'].append('verify_keep_or_vod_'+str(i))
  L.save()
def public():
 url='https://raw.githubusercontent.com/chromium/chromium/main/media/test/data/bear-320x240-video-only.webm'
 h='744978d48d76ab0a251cfa42e67ebbfadbd34afdb0c61579022c5a5484ad8504'
 if subprocess.run(['curl','-fsS','--max-time','20',url,'-o','test.webm']).returncode or hashlib.sha256(Path('test.webm').read_bytes()).hexdigest()!=h:
  L.report['flags'].append('vp8_reference_unavailable');return
 data=subprocess.check_output(['ffmpeg','-v','error','-i','test.webm','-vf','fps=8,scale=120:90','-pix_fmt','rgb24','-f','rawvideo','-'])
 n=120*90*3
 refs=[Image.frombytes('RGB',(120,90),data[i:i+n]).crop((16,17,104,67)) for i in range(0,len(data),n)]
 L.send(url)
 frames=[]
 for _ in range(14):
  im=L.screen()
  if im:frames.append(im.crop((24,3,112,53)))
  time.sleep(.12)
 def error(a,b):return round(sum(ImageStat.Stat(ImageChops.difference(a,b)).mean)/3,2)
 matches=[min((error(im,f),i) for i,f in enumerate(refs)) for im in frames]
 L.report['vp8']={'mae_frame':matches,'references':len(refs),'end':L.focus()}
 if not any(a<14 and b<14 and j-i>=3 and error(frames[x],frames[y])>2 for x,(a,i) in enumerate(matches) for y,(b,j) in enumerate(matches) if x<y):L.report['flags'].append('public_motion_unverified')
def player(ram):
 for k,name in enumerate(station.MEDIA):
  home();L.send(ROOT+'/'+name);time.sleep(8)
  if not L.visual('start'+str(k))['pattern_motion']:L.report['flags'].append('open_'+name)
  for op in ['decode','decode','mpv','decode','decode','exo']:
   if L.focus()!='VideoActivity':
    L.report['flags'].append('left_video');break
   a=act('bar_'+op);time.sleep(6)
   moving=L.visual(op+'_'+str(k))['pattern_motion']
   b=act('bar')
   changed={a.get('dec'),b.get('dec')}=={'hard','soft'} if op=='decode' else b.get('eng')==op and a.get('eng')==('mpv' if op=='exo' else 'exo')
   if not changed or a.get('acted')!='true' or not moving:L.report['flags'].append('verify_'+name+'_'+op)
   time.sleep(5)
  home();before=STATS[name]
  mime='application/vnd.apple.mpegurl' if k==2 else 'video/mp4'
  L.adb('shell','am','start','-W','-a','android.intent.action.VIEW','-n',L.pkg+'/.ui.activity.HomeActivity','-t',mime,'-d',ROOT+'/'+name)
  time.sleep(7);v=L.visual('VIEW_'+name)
  v['requests']=STATS[name]-before
  if not v['pattern_motion'] or not v['requests']:L.report['flags'].append('view_'+name)
  L.reset();L.launch();time.sleep(4)
 if ram==4096:public()
def run(mode,ram):
 layer.start(ram,mode,7)
 if 'Success' not in L.adb('install','-r','probe.apk'):raise RuntimeError('probe install')
 L.report['events']=[]
 if mode=='A':player(ram)
 else:switch()
 L.report['complete']=True
if __name__=='__main__':
 try:run(sys.argv[1],int(sys.argv[2]))
 finally:layer.finish()
 if L.report['flags']:raise SystemExit(2)
