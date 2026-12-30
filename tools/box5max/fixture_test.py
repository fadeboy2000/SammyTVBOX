"""Station transport test, not Android benchmarking. Run beside media/; pass station.py location on PYTHONPATH."""
import subprocess,json,time,urllib.request,hashlib,concurrent.futures,statistics,random
from pathlib import Path
from station import serve,STATS,ROOT,MEDIA
def get(url,headers=None):
 with urllib.request.urlopen(urllib.request.Request(url.replace(ROOT,base),headers=headers or {}),timeout=6) as r:return r.status,r.read()
def js(u):
 s,b=get(u);assert s==200;return json.loads(b)
base='http://127.0.0.1:8766'
server=serve()
cfg=js(base+'/config.json')
alt=js(base+"/alt.json");assert len(alt["sites"])==3
for entry in cfg['sites']+alt['sites']:
 u=entry['api']
 first=js(u)['list'][0]
 assert len(js(u+'?wd=Lab')['list'])==12
 assert len(js(u+'?t=1&pg=1')['list'])==12
 urls=js(u+'?ids='+first['vod_id'])['list'][0]['vod_play_url']
 assert len(urls.split('$$$'))==2 and all(k in urls for k in MEDIA)
 assert js(u+'?play=1')['url'].startswith(ROOT)
def fetch(i):
 rnd=random.Random(201+i)
 f=MEDIA[i%2] if i%3!=2 else 'seg%03d.ts'%rnd.randrange(58)
 p=Path('media')/f
 pos=rnd.randrange(p.stat().st_size-65536)
 s,b=get(base+'/'+f,{'Range':f'bytes={pos}-{pos+65535}'})
 with p.open('rb') as src:src.seek(pos);correct=src.read(65536)
 assert s==206 and b==correct
 return len(b)
with concurrent.futures.ThreadPoolExecutor(4) as pool:
 total=sum(pool.map(fetch,range(1200)))
def view(i):
 name=MEDIA[i%3]
 t=time.monotonic()
 run=subprocess.run(['ffmpeg','-nostdin','-v','error','-xerror','-ss',str((i*7)%90),'-threads','2','-i',base+'/'+name,'-map','0:v','-frames:v','24','-an','-vf','scale=96:54','-f','framemd5','-'],timeout=18,capture_output=True)
 frames=[f.split(',')[-1] for f in run.stdout.decode().splitlines() if not f.startswith('#')]
 assert not run.returncode and len(frames)==24 and len(set(frames))>=20,(name,i,run.stderr[:90],len(frames))
 return dict(name=name,seek_s=(i*7)%90,frames=len(frames),unique=len(set(frames)),elapsed_ms=round(1000*(time.monotonic()-t)))
clips=[view(i) for i in range(60)]
server.shutdown()
res={'http_range_requests':1200,'range_verified_bytes':total,'catalog_checks':len(cfg['sites']+alt['sites']),'clips':clips,'requests':dict(STATS)}
Path('fixture_results.json').write_text(json.dumps(res,indent=1))
print(total,len(clips),sum(c['frames'] for c in clips),min(c['unique'] for c in clips))
