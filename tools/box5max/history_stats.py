"""Read only stress.jsonl, memory.txt from selected Actions archives. Do not export free text."""
from pathlib import Path
import json,zipfile,hashlib,collections,statistics,re,math
def summarize(path):
 z=zipfile.ZipFile(path)
 count=collections.Counter(); kind=collections.Counter(); times=[]; pss=[]; duration=[];aggregate=[]
 def close():
  if 'main' in group:
   aggregate.append((group['main'],sum(group.values())))
 group={}
 for line in z.read('memory.txt').decode().splitlines():
  m=re.match(r"(\d+) (main[^ ]*) .*?\bPSS=(\d+)",line)
  if not m:continue
  if m[2]=='main':
   close();group={}
  group[m[2]]=int(m[3])
 close()
 for line in z.open('stress.jsonl'):
  r=json.loads(line); event=r['ev'];count[event]+=1
  if event!='end':continue
  count['stall_play_rounds']+=int(any('操作後一直播不動' in i for i in r.get('issues',[])))
  count['played']+=int(r.get('played') is True)
  count['no_pick']+=int(r.get('tried')==[])
  count['exception']+=int('exception' in r)
  count['issue_rounds']+=bool(r.get('issues'))
  count['empty_unmarked']+=r.get('played') is False and not r.get('tried') and not r.get('issues')
  for x in r.get('issues',[]):
   kind[next((w for w in ['操作後一直播不動','反應超過 2 秒','視窗按返回關不掉','操作中離開了播放頁','回到首頁','焦點','沒有反應'] if w in x),'其他')]+=1
  for f in r.get('tried',[]):
   count['tries']+=1
   if f.get('played'): times.append(f['ms'])
  count['decode_focus']+=len(re.findall(r'控制列:decode\b',r.get('trail','')))
  count['engine_focus']+=len(re.findall(r'控制列:player\b',r.get('trail','')))
  pss.append(r['pss']);duration.append(r['took'])
 def quant(v,p):return sorted(v)[math.ceil(p*len(v))-1] if v else None
 return dict(count=dict(count),median_round_ms=statistics.median(duration) if duration else None,issues=dict(kind),start_ms_P50=quant(times,.5),start_ms_P95=quant(times,.95),round_pss_max=max(pss,default=None),sample_n=len(aggregate),main_peak_MiB=round(max([a for a,b in aggregate],default=0)/1024,1),combined_peak_MiB=round(max([b for a,b in aggregate],default=0)/1024,1))
if __name__=='__main__':
 d=Path('history');res={}
 for item in json.loads((d/'list.json').read_text())['artifacts']:
  p=d/(str(item['id'])+'.zip')
  if not p.is_file():continue
  assert 'sha256:'+hashlib.sha256(p.read_bytes()).hexdigest()==item['digest']
  res[item['name']]=dict(id=item['id'],sha256=item['digest'],**summarize(p))
  print(item['name'],res[item['name']]['count'],res[item['name']]['issues'],list(res[item['name']].values())[-6:])
 Path('historical.json').write_text(json.dumps(res,ensure_ascii=False,indent=2))
