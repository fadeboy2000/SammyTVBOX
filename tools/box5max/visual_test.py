"""Sanity check for run.py motion heuristic. No Android UI is involved."""
import io,subprocess,json,importlib
from PIL import Image,ImageStat,ImageChops
from pathlib import Path
import run
from unittest.mock import patch
def seq(frames):
 run.tests=[]
 it=iter(frames)
 with patch.object(run,'screen',side_effect=lambda:next(it)), patch.object(run,'focus',return_value='VideoActivity'),patch.object(run,'save'),patch.object(run.time,'sleep'):
  return run.visual('local_reference')
def clip(n):
 p=subprocess.run(['ffmpeg','-v','error','-i','media/'+n,'-vf','fps=1,scale=160:90','-frames:v','15','-pix_fmt','rgb24','-f','rawvideo','-'],capture_output=True,check=True)
 k=160*90*3
 return [Image.frombytes('RGB',(160,90),p.stdout[i:i+k]).crop((12,14,148,70)) for i in range(0,len(p.stdout),k)]
res={}
for n in ['v264.mp4','v265.mp4','index.m3u8']:
 f=clip(n);res[n]={}
 for mode in ['moving','frozen','black']:
  group=[seq(f[i:i+3] if mode=='moving' else [f[i]]*3 if mode=='frozen' else [Image.new('RGB',(136,56))]*3) for i in range(0,15,3)]
  res[n][mode]=sum(r['pattern_motion'] for r in group)
print(res)
Path('visual_checks.json').write_text(json.dumps(res,indent=2))
