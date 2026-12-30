"""Drive the release's built-in operation scenarios on fresh lab devices."""
import sys,json,time,collections
import station,layer,run as L,soak
tokens='反應超過 焦點 一直播不動 一直轉圈 離開了播放頁 還在播 接著看 觀看紀錄 直播頁 播放頁 關不掉 三部都放不出來 選不到影片 搜尋中 結果頁 搜尋頁 五分鐘'.split()
def parse(data):
 rows=[]
 for line in data.splitlines():
  try:r=json.loads(line)
  except ValueError:continue
  if isinstance(r,dict):rows.append(r)
 return rows
def safe(r):
 x={k:r[k] for k in 'ms took pss threads sites settleMs slowKeyMs searchMs backMs seen empty played againPlayed again left ok fail first lives missing items'.split() if isinstance(r.get(k),(int,float))}
 if 'againTitle' in r:x['same']=bool(r.get('title')) and r['title']==r['againTitle']
 x['issues']=[next((t for t in tokens if t in str(i)),'other') for i in r.get('issues',[])]
 if 'exception' in r:x['issues'].append('exception')
 x['tries']=[{k:t[k] for k in ['ms','played'] if isinstance(t.get(k),(int,float))} for t in r.get('tried',[])+[r[k] for k in r if k.startswith('play') and isinstance(r[k],dict)]]
 return x
def search_start(path):
 # Match file ownership/context to a fresh file written by the app itself.
 # Only used on isolated emulators with synthetic data and no personal files.
 flags=L.report['flags']
 L.report['preflight']=[]
 for n in range(3):
  time.sleep(4)
  tail=parse(L.sh('tail -n 30 '+path+' 2>/dev/null'))
  errors=[r for r in tail if r.get('ev')=='error']
  if not errors:continue
  raw=str(errors[0].get('msg',''))
  kinds=['AccessDeniedException','FileNotFoundException','NoSuchFileException','IOException','EACCES','ENOENT','EPERM','Permission denied','SecurityException','IllegalStateException','JsonSyntaxException','NullPointerException','search.json','SearchStress.run']
  L.report['preflight'].append([k for k in kinds if k in raw])
  if not ('search.json' in raw or 'SearchStress.run' in raw):break
  L.reset()
  base='/data/media/0/Android/data/'+L.pkg+'/files/'
  assert L.sh('id -u')=='0' and L.report['api']=='30'
  L.sh('mv -f '+base+'stress.jsonl '+base+'search.json && cat /data/data/'+L.pkg+'/files/search.json > '+base+'search.json')
  L.report['plan_repaired']=L.sh('cat '+L.folder+'/search.json')==open('search.json').read()
  L.save()
  L.launch();return
def main(mode,ram,seconds=1200):
 station.Lab.include_live=mode=='live'
 layer.start(ram,mode,13)
 if not L.report['plan_readback']:raise RuntimeError('test plan missing')
 L.reset()
 path=L.folder+'/stress.jsonl'
 L.sh('setprop debug.sammytv.stress "'+soak.plan(mode,201)+'"')
 L.launch()
 if mode=='search':search_start(path)
 L.report['scripted_kills']=0
 start=last=time.monotonic();snap=start+35;size=None;sent=False
 flags=L.report['flags'];reason='time_limit'
 pid=L.sh('pidof '+L.pkg)
 while time.monotonic()-start<seconds:
  time.sleep(5)
  if not pid or pid!=L.sh('pidof '+L.pkg):
   end=parse(L.sh('tail -n 5000 '+path))
   if mode=='search' and sum(t.get('ev')=='kill' for t in end)>L.report['scripted_kills'] and L.report['scripted_kills']<8:
    L.report['scripted_kills']+=1;time.sleep(5)
    if not L.sh('pidof '+L.pkg):L.launch()
    time.sleep(5);pid=L.sh('pidof '+L.pkg);continue
   reason='process_changed';break
  new=L.sh('stat -c %s '+path+' 2>/dev/null')
  if size!=new:size=new;last=time.monotonic()
  if time.monotonic()-last>365:reason='no_progress';break
  rows=parse(L.sh('tail -n 30 '+path+' 2>/dev/null'))
  if mode=='search' and not sent and any(r.get('ev')=='dialog' and r.get('covered') for r in rows) and not any(r.get('ev')=='dialogClosed' for r in rows):
   L.key(4);sent=True
  if soak.assess_rows(mode,rows)['empty']>=5:reason='no_selections';break
  if any(r.get('ev') in ('done','error') for r in rows):reason='ended';break
  if time.monotonic()>=snap:
   L.visual('periodic');snap=time.monotonic()+60
   print('seconds',int(snap-60-start),'recent',soak.assess_rows(mode,rows),dict(station.STATS),flush=True)
 L.sh("setprop debug.sammytv.stress ''")
 rows=parse(L.adb('exec-out','tail','-n','5000',path,timeout=40))
 L.report['driver_errors']=[[t for t in ['SearchStress.run','search.json','EACCES','Permission denied','NoSuchFileException','FileNotFoundException','SecurityException','NullPointerException','JsonSyntaxException','IOException','IllegalStateException'] if t in str(r.get('msg',''))] for r in rows if r.get('ev')=='error']
 L.report['kill_marks']=sum(t.get('ev')=='kill' for t in rows)
 L.report['recoveries']=[dict(returned=t.get('page')=='CollectActivity',backMs=t.get('backMs'),issues=len(t.get('issues',[]))) for t in rows if t.get('kind')=='killed' and t.get('ev')=='end']
 counts=soak.assess_rows(mode,rows)
 rounds=[safe(r) for r in rows if r.get('ev')=='end']
 L.report.update(seed=201,reason=reason,driver_s=round(time.monotonic()-start),counts=counts,rounds=rounds,
  issues=dict(collections.Counter(i for r in rounds for i in r['issues'])),dialog_back=sent,
  sites=[r['sites'] for r in rows if r.get('ev')=='depot' and isinstance(r.get('sites'),int)])
 if reason!='time_limit':flags.append(reason)
 if not counts['mode_evidence'] or not station.STATS['config']:flags.append('no_evidence')
 for k in ('incidents','stalls','empty'):
  if counts[k]:flags.append(k)
 if mode=='live' and (not station.STATS['playlist'] or any(r.get('fail') for r in rounds)):flags.append('check_live')
 if mode=='history' and not any(r.get('same') and r.get('againPlayed') and r.get('left',0)>20000 and r.get('again',0)>=r['left']-20000 for r in rounds):flags.append('resume_unverified')
 if mode=='search' and not station.STATS['search']:flags.append('search_unverified')
 if any(r.get('missing') for r in rounds):flags.append('missing')
 L.report['complete']=True
if __name__=='__main__':
 try:main(sys.argv[1],int(sys.argv[2]))
 finally:layer.finish()
 if L.report['flags']:raise SystemExit(2)
