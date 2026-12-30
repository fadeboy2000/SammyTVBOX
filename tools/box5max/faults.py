"""Controlled failures only on the runner's isolated HLS origin."""
import sys,time,re,threading,collections,os
from pathlib import Path
import layer,run as L,station
class Origin(station.Lab):
 fault='normal'
 hits=collections.Counter()
 def do_GET(self):
  path=self.path.split('?',1)[0]
  m=re.fullmatch(r'/trial(\d+)/(index\.m3u8|seg\d{3}\.ts)',path)
  if not m:return super().do_GET()
  name=m[2];self.path='/'+name
  if int(m[1])%8==7 and int(m[1])<40 and name.endswith(".ts") and self.fault=="normal":time.sleep(1.1)
  f=self.fault
  if name.endswith('.ts'):
   self.hits[f]+=1
   if f=='503':return self.send_error(503)
   if f=='offline':self.close_connection=True;return
   if f=='slow':
    payload=(Path('media')/name).read_bytes()
    self.send_response(200);self.send_header('Content-Type','video/mp2t')
    self.send_header('Content-Length',str(len(payload)));self.end_headers()
    if self.command=='HEAD':return
    try:
     for i in range(0,len(payload),10240):
      self.wfile.write(payload[i:i+10240])
      if self.fault==f:time.sleep(.1)
    except OSError:pass
    return
  super().do_GET()
def run(ram):
 station.Lab=Origin
 layer.start(ram,'C',12)
 L.report['events']=events=[]
 pid=L.sh('pidof '+L.pkg)
 flags=L.report['flags']
 t0=time.monotonic()
 cases=['slow','offline','503','sleep','background','trim','seek','midcut']
 for n in range(40):
  case=cases[n%len(cases)]
  start=time.monotonic()
  url=station.ROOT+'/trial'+str(n)+'/index.m3u8'
  row={'i':n,'case':case,'s':L.now()};events.append(row)
  def at(s):
   time.sleep(max(0,start+s-time.monotonic()))
  def check(k):
   row[k]=L.visual(str(n)+'_'+k)['pattern_motion']
   return row[k]
  fault='offline' if case=='midcut' else case
  before=Origin.hits.copy()
  if case in ('slow','offline','503'):Origin.fault=case
  L.send(url)
  at(10);check('initial')
  if case=='sleep':
   L.key(223);time.sleep(4);row['asleep']='mWakefulness=Asleep' in L.sh('dumpsys power')
   time.sleep(4);L.key(224);L.sh('wm dismiss-keyguard')
  elif case=='background':
   L.key(3);time.sleep(6);row['away']=L.focus()=='away';L.launch()
  elif case=='trim':
   row['trim_sent']=L.sh('am send-trim-memory '+L.pkg+' RUNNING_CRITICAL 2>&1 && echo accepted')=='accepted'
  elif case=='seek':
   for k in [22,22,22,21,21,23,126]:L.key(k)
  elif case=='midcut':
   Origin.fault=fault;L.key(22);L.key(22)
  at(29);check('during')
  at(36);Origin.fault='normal'
  row['fault_attempts']=Origin.hits[fault]-before[fault]
  row['restored_s']=L.now()
  if case in ('slow','offline','503','midcut') and not row['fault_attempts']:flags.append('no_injection_'+str(n))
  at(46);check('auto10')
  at(58);ok=check('auto22')
  if not ok:
   flags.append('no_auto22_'+str(n))
   L.key(126);time.sleep(6)
   if not check('manual_play'):
    L.send(station.ROOT+'/trial'+str(100+n)+'/index.m3u8')
    time.sleep(8);check('manual_reopen')
  at(82);check('final')
  row['normal_segments']=Origin.hits['normal']-before['normal']
  if not row['final'] or not row['normal_segments']:flags.append('unverified_'+str(n))
  for k in ['asleep','trim_sent','away']:
   if row.get(k)==False:flags.append('unverified_'+k+'_'+str(n))
  if not pid or pid!=L.sh('pidof '+L.pkg):
   flags.append('pid_change_'+str(n));pid=L.sh('pidof '+L.pkg)
  if L.focus()=='VideoActivity':L.key(4)
  print(row,flush=True);L.save();at(90)
 L.report.update(observed_s=round(time.monotonic()-t0),complete=True)
if __name__=='__main__':
 try:run(int(sys.argv[2]))
 finally:layer.finish()
 if L.report['flags']:raise SystemExit(2)
