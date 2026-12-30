"""Three synthetic live channels; HLS playlists roll with wall time, never point outside the lab."""
import time,re,sys,collections,math,os
from pathlib import Path
import station,layer,ops,run as L
from station import ROOT,STATS
clock=None
playlists=[set() for _ in range(3)]
segments=[set() for _ in range(3)]
def index(n,head):
 s=['#EXTM3U','#EXT-X-VERSION:3','#EXT-X-TARGETDURATION:3','#EXT-X-MEDIA-SEQUENCE:'+str(head),
    '#EXT-X-DISCONTINUITY-SEQUENCE:'+str((head+20*n-1)//60 if head+20*n>0 else 0)]
 for i in range(head,head+6):
  segment=(i+20*n)%60
  if not segment and (i+20*n)>0:s.append('#EXT-X-DISCONTINUITY')
  s+=['#EXTINF:'+durations[segment]+',',str(i)+'.ts']
 return '\n'.join(s)+'\n'
def setup():
 global clock,durations
 durations=re.findall(r'#EXTINF:([\d.]+),',Path('media/index.m3u8').read_text())
 assert len(durations)==60 and all(1.2<float(x)<2.3 for x in durations)
 clock=time.monotonic()
 station.Lab=Origin
class Origin(station.Lab):
 def do_GET(self):
  p=self.path.split('?',1)[0]
  match=re.fullmatch(r'/ch([012])/(main\.m3u8|(\d+)\.ts)',p)
  if p=='/channels.m3u':
   STATS['playlist']+=1
   payload='#EXTM3U\n'+''.join('#EXTINF:-1 group-title="BoxLab",Lab '+str(i)+'\n'+ROOT+'/ch'+str(i)+'/main.m3u8\n' for i in range(3))
  elif match:
   n=int(match[1])
   if match[3] is not None:
    seq=int(match[3]);segments[n].add(seq)
    self.path='/seg%03d.ts'%((seq+20*n)%60)
    return super().do_GET()
   head=int((time.monotonic()-clock)/(sum(map(float,durations))/60))
   playlists[n].add(head)
   payload=index(n,head);STATS['rolling']+=1
  else:return super().do_GET()
  b=payload.encode()
  self.send_response(200);self.send_header('Cache-Control','no-cache, no-store')
  self.send_header('Content-Type','application/vnd.apple.mpegurl' if match else 'audio/x-mpegurl')
  self.send_header('Content-Length',str(len(b)));self.end_headers()
  if self.command!='HEAD':self.wfile.write(b)
def count_live(t):
 return (t.get('top')=='LiveActivity' and len(t['colour'])==3 and min(t['colour'])>.14 and min(t['delta'])>.18)
if __name__=='__main__':
 setup()
 try:ops.main('live',int(sys.argv[2]),seconds=540)
 finally:
  L.report['case']='rolling'
  L.report['rolling']=[dict(unique_heads=len(p),unique_segments=len(s),first=min(s,default=None),last=max(s,default=None)) for p,s in zip(playlists,segments)]
  L.report['moving_live']=sum(count_live(x) for x in L.tests)
  if not L.report['moving_live'] or sum(len(x)>2 for x in playlists)<2 or sum(len(x)>6 for x in segments)<2:L.report['flags'].append('insufficient_streaming')
  layer.finish()
 if L.report['flags']:raise SystemExit(2)
