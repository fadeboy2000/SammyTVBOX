"""Telemetry for clean, disposable AVDs. Only numeric/allowlisted evidence is retained."""
import json,sys,threading,time,statistics,collections,re,os
from pathlib import Path
import run as L
import station
def memory(rows):
 samples=[x for x in rows if x.get('main',{}).get('pss_kib')]
 if not samples:return {'count':0}
 def total(x):return sum((v.get("pss_kib") or 0) for v in x.values() if isinstance(v,dict))/1024
 def peak(k):return round(max(x['main'].get(k) or 0 for x in samples)/1024,1)
 def med(l):return round(statistics.median(map(total,l)),1)
 def window(lo,hi):return [x for x in samples if lo<=x['s']<hi]
 first=samples[0]['s'];last=samples[-1]['s']
 blocks=[med(v) if (v:=window(first+i,first+i+900)) else None for i in range(0,int(last-first)+1,900)]
 return dict(count=len(samples),span_s=round(last-first),main_pids=len({x['main']['pid'] for x in samples}),
  peak_pss=peak('pss_kib'),peak_native=peak('native_kib'),peak_java=peak('java_kib'),
  max_threads=max(x['main'].get('threads') or 0 for x in samples),peak_total=round(max(map(total,samples)),1),
  min_free=round(min([x['avail_kib'] for x in samples if x.get('avail_kib')] or [0])/1024,1),median_15m=blocks,
  tail_minus_warm=round(med(window(last-900,last+1))-med(window(first+900,first+1800)),1) if last-first>2700 and window(first+900,first+1800) else None)
def start(ram,case,gap=20):
 L.stop=threading.Event();L.monitor=threading.Thread(target=L.samples,daemon=True)
 L.stats=[];L.tests=[];L.sample_gap=gap
 L.report=dict(version_expected=10201,case=case,requested_mib=ram,trials=L.tests,samples=L.stats,flags=[])
 def save():
  L.report.update(elapsed_s=L.now(),requests=dict(station.STATS))
  p=Path('result/stats.tmp');p.write_text(json.dumps(L.report));p.replace('result/stats.json')
 L.save=save
 station.serve()
 L.prepare()
 if L.report['guest_cores']!='0-3' or not .85*ram<L.report['total_kib']/1024<1.03*ram:raise SystemExit('AVD configuration mismatch')
 L.sh('logcat -c')
 L.sh('svc power stayon true')
 L.save()
def finish():
 L.stop.set()
 reason=L.sh('dumpsys activity exit-info '+L.pkg)
 L.report['exit_counts']=dict(collections.Counter(re.findall(r'reason=\d+ \(([A-Z_]+)\)',reason)))
 L.report['log_signals']={s:L.num(L.sh('logcat -d -b crash -b main -b system | grep -F -c "'+s+'"'),r'(\d+)') for s in ['FATAL EXCEPTION','ANR in '+L.pkg,'Fatal signal','OutOfMemoryError']}
 L.report['memory']=memory(L.stats)
 if not L.report['memory']['count']:L.report['flags'].append('no_memory_samples')
 if any(L.report['log_signals'].values()):L.report['flags'].append('log_signal_check_attribution')
 if set(L.report['exit_counts']).intersection({'ANR','CRASH','CRASH_NATIVE','LOW_MEMORY'}):L.report['flags'].append('abnormal_exit')
 L.save()
 print('SUMMARY',json.dumps({k:v for k,v in L.report.items() if k not in {'trials','samples','rounds','events'}}),flush=True)
def endurance(phase):
 start(4096,phase,27)
 L.send(station.ROOT+'/v264.mp4')
 time.sleep(10)
 t=time.monotonic();begin=L.now();L.report['series_start']=begin
 initial=L.sh('pidof '+L.pkg)
 if not initial:raise RuntimeError('no main pid')
 L.report['events']=[]
 count=0
 for i in range(241):
  time.sleep(max(0,t+60*i-time.monotonic()))
  if L.sh('pidof '+L.pkg)!=initial:
   L.report['flags'].append('main_process_changed');break
  # Only phase 2 simulates a brief sleep/wake roughly twice an hour.
  if phase=='D2' and i in range(20,240,30):
   L.key(223);time.sleep(7);L.key(224);L.sh('wm dismiss-keyguard');time.sleep(7)
   L.report['events'].append({'minute':i,'action':'sleep_wake'})
  v=L.visual('sample'+str(i))
  v['minute']=i
  if v['pattern_motion']:count+=1
  if i%10==0:print('minute',i,'moving samples',count,'memory',memory(L.stats),flush=True)
  if i>=2 and all(not x['pattern_motion'] for x in L.tests[-3:]) and i%3==2:
   L.report['flags'].append('motion_gap_'+str(i))
   if L.focus()=='VideoActivity':L.key(126)
   else:L.send(station.ROOT+'/v264.mp4')
   L.report['events'].append({'minute':i,'action':'attempt_resume'})
  if i>=10 and count==0:break
  L.report.update(moving=count,points=len(L.tests),observed_s=round(time.monotonic()-t))
  L.save()
 if len(L.tests)!=241 or time.monotonic()-t<14400:L.report['flags'].append('incomplete')
 if count<241:L.report['flags'].append('unverified_samples')
 L.report['complete']=True
if __name__=='__main__':
 try:endurance(sys.argv[1])
 finally:
  if hasattr(L,'report'):finish()
 if L.report['flags']:raise SystemExit(2)
