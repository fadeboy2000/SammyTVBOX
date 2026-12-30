"""Hold the video bitstream constant and vary presence of a silent AAC track."""
import time,sys,subprocess,json
from pathlib import Path
import layer,run as L,station,anr,ui
def cmd(*args):return subprocess.check_output(args,text=True).strip()
def prep(track):
 src='media/v264.mp4';tmp='media/remux.mp4'
 m=['-map','0:a:0'] if track=='silentAAC' else ['-an']
 cmd('ffmpeg','-v','error','-y','-i',src,'-map','0:v:0',*m,'-c','copy','-movflags','+faststart',tmp)
 def fingerprint(f):
  return cmd('ffmpeg','-v','error','-i',f,'-map','0:v:0','-c','copy','-f','hash','-hash','sha256','-')
 a=fingerprint(src);b=fingerprint(tmp)
 assert a==b
 streams=cmd('ffprobe','-v','error','-show_entries','stream=codec_name','-of','csv=p=0',tmp).splitlines()
 assert streams==(['h264','aac'] if track=='silentAAC' else ['h264'])
 Path(tmp).replace(src)
 return dict(streams=streams,video_sha256=a.split('=')[-1])
def run(track,ram,meta):
 layer.start(ram,track,7)
 assert 'Success' in L.adb('install','-r','probe.apk')
 L.report.update(events=[],input=meta,observations=[])
 flags=L.report['flags']
 L.send(station.ROOT+'/v264.mp4');time.sleep(9)
 if not L.visual('baseline')['pattern_motion']:flags.append('baseline')
 start=time.monotonic()
 a=ui.act('bar_mpv')
 t=time.monotonic()
 L.report['action_ms']=round(1000*(t-start))
 if a.get('eng')!='exo' or a.get('acted')!='true':flags.append('switch_unverified')
 for delay in [6,18,36,55]:
  time.sleep(max(0,t+delay-time.monotonic()))
  begin=round(time.monotonic()-t,2)
  v=L.visual('sample'+str(delay))
  end=round(time.monotonic()-t,2)
  L.report['observations'].append(dict(planned=delay,begin=begin,end=end,moving=v['pattern_motion']))
  if not v['pattern_motion']:flags.append('motion_gap_'+str(delay))
 b=ui.act('bar')
 if b.get('eng')!='mpv':flags.append('label_unverified')
 L.report['complete']=True
if __name__=='__main__':
 meta=prep(sys.argv[1])
 try:run(sys.argv[1],int(sys.argv[2]),meta)
 finally:
  L.report['anr_diagnostic']=anr.diagnose()
  if L.report['anr_diagnostic']['events']:L.report['flags'].append('anr_event')
  layer.finish()
 if L.report['flags']:raise SystemExit(2)
