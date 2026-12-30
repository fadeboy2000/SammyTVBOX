"""Targeted follow-ups only; other matrices are never re-dispatched."""
import sys,time,re,tempfile,sqlite3,io,json,runpy,collections
import xml.etree.ElementTree as ET
from pathlib import Path
from PIL import Image
import layer,station,ui,ops,anr,run as L
from station import ROOT,STATS
def saved(alt):
 with tempfile.TemporaryDirectory() as d:
  for suffix in ['','-wal','-shm']:
   L.adb('pull','/data/data/'+L.pkg+'/databases/tv'+suffix,d+'/tv'+suffix)
  try:
   db=sqlite3.connect(d+'/tv')
   result=db.execute('SELECT home FROM Config WHERE type=0 and url=?',(ROOT+('/alt.json' if alt else '/config.json'),)).fetchone()
   db.close()
   if not result:return -2
   for i,name in enumerate(station.NAMES[alt]):
    if name in str(result[0]):return i
   return -3
  except sqlite3.Error:return -4
def picker(alt):
 s=L.sh('uiautomator dump /sdcard/sites.xml >/dev/null && cat /sdcard/sites.xml')
 try:nodes=list(ET.fromstring(s).iter('node'))
 except ET.ParseError:return {},{}
 labels={};flags={}
 for v in nodes:
  if v.get('package')!=L.pkg:continue
  name=v.get('resource-id','').split('/')[-1]
  if name in ['recycler','text','state','category','empty','title']:flags[name]=flags.get(name,0)+1
  for i,label in enumerate(station.NAMES[alt]):
   if label.lower() in v.get('text','').lower():labels[i]=v
 return labels,flags
def navigate(ram,preload=None,select=None):
 layer.start(ram,'sitepick',7)
 assert 'Success' in L.adb('install','-r','probe.apk')
 L.report['events']=[]
 L.reset()
 p='/data/data/'+L.pkg+'/files/source_health.json'
 rows=[dict(name='Box'+name,url=ROOT+'/'+f+'.json',score=96,ok=True,sites=3,time=int(time.time()*1000),origin='Lab',history=[True]) for name,f in [('Alpha','config'),('Beta','alt')]]
 Path('health.json').write_text(json.dumps(rows))
 uid=L.sh('stat -c %u /data/data/'+L.pkg)
 assert uid.isdigit() and int(uid)>=10000
 L.adb('push','health.json',p);L.sh('chown '+uid+' '+p+' && restorecon '+p)
 if preload:preload()
 L.launch();time.sleep(8)
 rounds=L.report['rounds']=[]
 for alt,target in enumerate(('cms','oak')):
  ui.home()
  ui.act('switchSource');time.sleep(1);ui.act('txtBoxBeta' if alt else 'txtBoxAlpha')
  time.sleep(10)
  for i,desired in enumerate([1,2,0,1,2,0]):
   pre=saved(alt)
   ui.act('switchSite');time.sleep(1.5)
   labels,flags=picker(alt)
   hit=desired in labels
   stats=STATS.copy()
   if select:select(alt,desired,i,labels)
   elif hit:L.tap(labels[desired])
   else:
    for _ in range(3):L.key(19)
    for _ in range(desired):L.key(20)
    L.key(23)
   time.sleep(5)
   post=saved(alt)
   delta=[STATS[target+'/'+str(k)]-stats[target+'/'+str(k)] for k in range(3)]
   row=dict(depot=target,target=desired,pre=pre,post=post,labels=sorted(labels),widgets=flags,requests=delta,tap=hit)
   if select:row.update(tap=False,method='accessibility' if hit and i%2 else 'dpad')
   row['verified']=pre>=0 and post==desired and pre!=post and delta[desired]>0
   if not row['verified']:L.report['flags'].append('check_'+target+str(i))
   rounds.append(row);L.save()
   if L.focus()!='HomeActivity':ui.home()
   elif not hit:
    remaining,_=picker(alt)
    if remaining:L.key(4);time.sleep(1)
 L.report['complete']=True
def stalls():
 out=[]
 for r in ops.parse(L.adb('exec-out','tail','-n','5000',L.folder+'/stress.jsonl',timeout=40)):
  if r.get('ev')!='stall':continue
  frames=[]
  for line in str(r.get('stack','')).splitlines():
   m=re.fullmatch(r'((?:com\.fongmi\.|androidx?\.|java\.|kotlin\.|is\.xyz\.|dalvik\.)[A-Za-z0-9_.$<>-]{1,170})\([a-zA-Z0-9_.$ -]+(?::([0-9]+))?\)',line.strip())
   if m:frames.append([m[1],int(m[2] or 0)])
  out.append(dict(ms=r.get('ms') if isinstance(r.get('ms'),int) else None,frames=frames[:25]))
 return out
if __name__=='__main__':
 mode=sys.argv[1];ram=int(sys.argv[2])
 if mode=='transition':
  runpy.run_module('transition',run_name='__main__')
  sys.exit()
 try:
  if mode=='sitepick':navigate(ram)
  else:
   ops.main(mode,ram)
   L.report['stall_frames']=stalls()
 finally:
  L.report['anr_diagnostic']=anr.diagnose()
  if L.report['anr_diagnostic']['events']:L.report['flags'].append('anr_event')
  layer.finish()
 if L.report['flags']:raise SystemExit(2)
