"""Observe the same repeated external handoff with a single Back or a confirmed Home."""
import re,sys,time,json,xml.etree.ElementTree as ET
from pathlib import Path
import layer,run as L,station,ui,diagnostics,anr
class Unique(station.Lab):
 def do_GET(self):
  self.path=re.sub('^/lab[0-9]+/','/',self.path)
  return super().do_GET()
def snapshot():
 active=L.sh('dumpsys activity activities')
 mem=L.sh('dumpsys meminfo '+L.pkg)
 records=[line for line in active.splitlines() if 'Hist #' in line and L.pkg in line]
 return dict(s=L.now(),home=sum('HomeActivity' in l for l in records),video=sum('VideoActivity' in l for l in records),
   activities=L.num(mem,r'Activities:\s+(\d+)'),roots=L.num(mem,r'ViewRootImpl:\s+(\d+)'),views=L.num(mem,r'Views:\s+(\d+)'),
   main_pss=L.num(mem,r'TOTAL PSS:\s+(\d+)'),java=L.num(mem,r'Java Heap:\s+(\d+)'),native=L.num(mem,r'Native Heap:\s+(\d+)'))
def repeated(mode,ram):
 station.Lab=Unique
 layer.start(ram,mode,5)
 L.report['heap_max']=L.sh('getprop dalvik.vm.heapsize')
 L.report['large_heap']='LARGE_HEAP' in L.sh('dumpsys package '+L.pkg)
 L.report['rounds']=rows=[]
 pid=L.sh('pidof '+L.pkg);flags=L.report['flags']
 for i in range(36):
  begin=time.monotonic()
  row={'n':i,'initial':L.focus()};rows.append(row)
  url=station.ROOT+'/lab'+str(i)+'/index.m3u8'
  pre=station.STATS['segment']
  L.send(url)
  time.sleep(7)
  row.update(snapshot())
  row['new_segments']=station.STATS['segment']-pre
  row['moving']=L.visual('play'+str(i))['pattern_motion']
  if not row['moving'] or not row['new_segments']:flags.append('check_'+str(i))
  if not pid or pid!=L.sh('pidof '+L.pkg):
   flags.append('pid_change');break
  if L.focus()=='VideoActivity':L.key(4);time.sleep(.8)
  row['one_back']=L.focus()
  if mode=='confirmHome':ui.home()
  row['end']=L.focus()
  L.save()
  if mode=='confirmHome' and row['end']!='HomeActivity':flags.append('not_home_'+str(i))
  if i>4 and not any(x['moving'] for x in rows[-5:]):flags.append('no_motion');break
  time.sleep(max(0,19+begin-time.monotonic()))
 L.report['post']=snapshot();L.report['complete']=len(rows)==36
def seed_scores():
 # Only for a synthetic, disposable AVD. Retain all other test settings.
 if L.sh('getprop ro.kernel.qemu')!='1' or L.sh('id -u')!='0':raise RuntimeError('lab only')
 base='/data/data/'+L.pkg
 name=base+'/shared_prefs/'+L.pkg+'_preferences.xml'
 uid=L.sh('stat -c %u '+base)
 assert uid.isdigit() and int(uid)>=10000
 data=L.sh('cat '+name)
 root=ET.fromstring(data) if data else ET.Element('map')
 key='site_selftest'
 for child in list(root):
  if child.get('name')==key:root.remove(child)
 scores={station.ROOT+'/'+cfg+'.json\n'+k:[95,int(time.time()*1000)] for cfg,labels in zip(['config','alt'],station.NAMES) for k in labels}
 ET.SubElement(root,'string',name=key).text=json.dumps(scores)
 ET.ElementTree(root).write('seed.xml',encoding='utf-8',xml_declaration=True)
 L.adb('push','seed.xml',name)
 L.sh('chown '+uid+' '+name+' && chmod 600 '+name+' && restorecon '+name)
 L.report['fixture_scores']=key in L.sh('cat '+name)
if __name__=='__main__':
 mode=sys.argv[1];ram=int(sys.argv[2])
 try:
  if mode=='rated':
   diagnostics.navigate(ram,seed_scores);L.report['case']=mode
  else:repeated(mode,ram)
 finally:
  L.report['anr_diagnostic']=anr.diagnose();layer.finish()
 if L.report['flags'] or L.report['anr_diagnostic']['events']:raise SystemExit(2)
