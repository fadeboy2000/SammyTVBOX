"""Extended optional operation driver on an already prepared, disposable AVD.
Requires the same test-only AVD and APK used by run.py. Not for personal devices.
No production or external sources are selected as test targets.
"""
import argparse,json,time,threading
from pathlib import Path
import run as lab
from station import serve,ROOT,STATS,Lab

def assess_rows(mode, rows):
 ends=[r for r in rows if r.get('ev')=='end']
 failed=sum(len(r.get('issues',[]))+int('exception' in r) for r in ends)
 picked=sum(len(r.get('tried',[])) for r in ends)
 unseen=sum(r.get('played') is False and not r.get('tried') for r in ends)
 def moving(x):
  if isinstance(x,list):return any(map(moving,x))
  if not isinstance(x,dict):return False
  return x.get('played') is True or any(moving(v) for v in x.values() if isinstance(v,(list,dict)))
 progressed=sum(moving(r) for r in ends)
 evidence=progressed if mode in ['player','mpv','search'] else len(ends)
 if mode=='history':evidence=sum(r.get('againPlayed') is True for r in ends)
 if mode=='live':evidence=sum(int(r.get('ok',0)) for r in ends)
 return dict(finished=len(ends),incidents=failed,film_tries=picked,empty=unseen,
             playback_rounds=progressed,mode_evidence=evidence,
             stalls=sum(r.get('ev')=='stall' for r in rows),
             interrupted=max(0,sum(r.get('ev')=='begin' for r in rows)-len(ends)))
def plan(mode,seed):
 return 'S|0|0|3|500|mix' if mode=='search' else f'O|{mode}|0|{seed}'
def run(mode,seconds,seed):
 adb,sh=lab.adb,lab.sh
 if sh('getprop ro.kernel.qemu')!='1' or sh('getprop ro.build.version.sdk')!='30':
  raise SystemExit('Only disposable API 30 AVDs are supported')
 if 'primaryCpuAbi=armeabi-v7a' not in sh('dumpsys package '+lab.pkg):
  raise SystemExit('Run the official APK smoke test first')
 if not sh('getprop debug.sammytv.noauto')=='1':
  raise SystemExit('CI isolation setting is missing')
 if sh('id -u')!='0':raise SystemExit('Use the prepared disposable CI emulator')
 directory=Path('result');directory.mkdir(exist_ok=True)
 target=directory/f'soak-{mode}-{seed}.json'
 if target.exists():raise SystemExit('Select a new seed or results directory')
 lab.reset()
 # Only retire the harness progress files in the dedicated emulator.
 for n in ['stress.jsonl','stress.done']:
  sh('rm -f '+lab.folder+'/'+n)
 config={'words':['Lab','Lab 1','Lab 2'],'depots':[{'name':'BoxLab','url':ROOT+'/config.json'}]}
 Path('search.json').write_text(json.dumps(config))
 adb('push','search.json',lab.folder+'/search.json')
 sh('chmod 644 '+lab.folder+'/search.json')
 uid=sh('stat -c %u /data/data/'+lab.pkg)
 if not uid.isdigit() or int(uid)<10000:raise RuntimeError('app uid')
 sh('chown '+uid+' /data/media/0/Android/data/'+lab.pkg+'/files/search.json')
 # OperationStress uses the private copy first when present.
 sh('run-as '+lab.pkg+" sh -c 'cat "+lab.folder+"/search.json > files/search.json'")
 lab.stats=[];lab.stop=threading.Event();stop='time_limit';rows=[]
 Lab.include_live=mode=='live'
 server=serve()
 start=time.monotonic();last=start;lines=-1
 try:
  sh('setprop debug.sammytv.stress "'+plan(mode,seed)+'"')
  lab.launch()
  threading.Thread(target=lab.samples,daemon=True).start()
  while time.monotonic()-start<seconds:
   time.sleep(6)
   if not sh('pidof '+lab.pkg):stop='process_absent';break
   path=lab.folder+'/stress.jsonl'
   size=sh('stat -c %s '+path+' 2>/dev/null')
   if size!=lines:lines=size;last=time.monotonic()
   if time.monotonic()-last>200:stop='no_driver_progress';break
   recent=[json.loads(x) for x in sh('tail -n 16 '+path+' 2>/dev/null').splitlines() if x.startswith('{') and x.endswith('}')]
   if assess_rows(mode,recent)['empty']>=4:stop='empty_selection_loop';break
   if any(r.get('ev') in ('done','error') for r in recent):stop='driver_ended';break
   if mode=='search' and any('dialog'==r.get('ev') and r.get('covered') for r in recent) and not any(r.get('ev')=='dialogClosed' for r in recent):lab.key(4)
 finally:
  lab.stop.set();sh("setprop debug.sammytv.stress ''")
  lab.reset();server.shutdown()
  text=adb('exec-out','cat',lab.folder+'/stress.jsonl',timeout=40)
  for x in text.splitlines():
   try:rows.append(json.loads(x))
   except ValueError:continue
  totals=assess_rows(mode,rows)
  result=dict(mode=mode,seed=seed,elapsed=round(time.monotonic()-start),reason=stop,
              counts=totals,requests=dict(STATS),samples=lab.stats)
  target.write_text(json.dumps(result,indent=1))
  print(json.dumps(totals))
 if (mode=='live' and not STATS['playlist']) or stop!='time_limit' or not totals['mode_evidence'] or totals['incidents'] or totals['stalls'] or not STATS['config']:raise SystemExit(2)

if __name__=='__main__':
 p=argparse.ArgumentParser()
 p.add_argument('mode',choices=['home','search','player','mpv','history','settings','live'])
 p.add_argument('--seconds',type=int,default=900)
 p.add_argument('--seed',type=int,default=6)
 p.add_argument('--disposable-emulator',action='store_true')
 a=p.parse_args()
 if not a.disposable_emulator or not 60<=a.seconds<=10800 or not 0<=a.seed<100000:
  p.error('Disposable emulator only, duration 60..10800 seconds, seed 0..99999')
 run(a.mode,a.seconds,a.seed)
