"""Host-only test warehouse, three CMS endpoints, HTTP range and HLS. No outbound requests."""
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
import json,re,threading,collections
from pathlib import Path
from urllib.parse import urlsplit,parse_qs
ROOT='http://10.0.2.2:8766'
MEDIA=['v264.mp4','v265.mp4','index.m3u8']
STATS=collections.Counter()
NAMES=[['Maple','Cedar','Willow'],['Birch','Aspen','Spruce']]
class Lab(BaseHTTPRequestHandler):
 def log_message(self,*args):pass
 def do_HEAD(self):self.do_GET()
 def do_GET(self):
  u=urlsplit(self.path);path=u.path.lstrip('/');q=parse_qs(u.query)
  if path in ('config.json','alt.json'):
   data=dict(sites=[dict(key='Lab'+str(i),name='Lab'+str(i),type=1,api=ROOT+'/cms/'+str(i),searchable=1,filterable=0,quickSearch=1) for i in range(3)])
   if getattr(self,'include_live',False):data['lives']=[dict(name='Lab',type=0,url=ROOT+'/channels.m3u')]
   STATS['config']+=1
   if path=='alt.json':
    STATS['alt']+=1
    for i,site in enumerate(data['sites']):site.update(name='Oak'+str(i),key='Oak'+str(i),api=ROOT+'/oak/'+str(i))
   for i,site in enumerate(data['sites']):
    label=NAMES[int(path=='alt.json')][i]
    site.update(name=label,key=label)
  elif path=='channels.m3u':
   STATS['playlist']+=1
   b=('#EXTM3U\n'+''.join('#EXTINF:-1 group-title="Lab",Channel '+str(i)+'\n'+ROOT+'/'+key+'\n' for i,key in enumerate(MEDIA))).encode()
   self.send_response(200);self.send_header('Content-Type','audio/x-mpegurl');self.send_header('Content-Length',str(len(b)));self.end_headers()
   if self.command!='HEAD':self.wfile.write(b)
   return
  elif re.fullmatch('(cms|oak)/[012]',path):
   n=int(path[-1]);items=[dict(vod_id=str(i),vod_pic='',vod_name='Lab '+str(i),vod_remarks='test') for i in range(1,13)]
   STATS['site_'+str(n)]+=1
   STATS[path]+=1
   if 'wd' in q:STATS['search']+=1
   if 'ids' in q:
    STATS['detail']+=1
    urls=['E'+str(i+1)+'$'+ROOT+'/'+MEDIA[(i+n)%3] for i in range(3)]
    data={'list':[dict(items[0],vod_id=q['ids'][0],vod_play_from='LabA$$$LabB',vod_play_url='#'.join(urls)+'$$$'+'#'.join(urls[::-1]))]}
   elif 'play' in q:
    STATS['resolve']+=1;data={'parse':0,'url':ROOT+'/'+MEDIA[n]}
   else:
    STATS['catalog']+=1;data={'class':[dict(type_id='1',type_name='Lab')],'list':items,'page':1,'pagecount':1,'total':12,'limit':12}
  elif path in MEDIA or re.fullmatch(r'seg\d{3}\.ts',path):
   f=Path('media')/path
   if not f.is_file():return self.send_error(404)
   size=f.stat().st_size;start=0;end=size-1
   r=re.fullmatch(r'bytes=(\d+)-(\d*)',self.headers.get('Range',''))
   if r:start=int(r[1]);end=min(end,int(r[2] or end))
   if start>end:return self.send_error(416)
   self.send_response(206 if r else 200)
   self.send_header('Content-Type',{'.ts':'video/mp2t','.m3u8':'application/vnd.apple.mpegurl','.mp4':'video/mp4'}[f.suffix])
   self.send_header('Accept-Ranges','bytes')
   if r:self.send_header('Content-Range',f'bytes {start}-{end}/{size}')
   self.send_header('Content-Length',str(1+end-start));self.end_headers()
   if self.command=='HEAD':return
   STATS['segment' if path.endswith('.ts') else path]+=1
   try:
    with f.open('rb') as src:
     src.seek(start)
     while start<=end:
      b=src.read(min(65536,1+end-start))
      if not b:break
      self.wfile.write(b);start+=len(b)
   except (BrokenPipeError,ConnectionResetError):pass
   return
  else:return self.send_error(404)
  b=json.dumps(data).encode()
  self.send_response(200);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(b)));self.end_headers()
  if self.command!='HEAD':self.wfile.write(b)
def serve():
 srv=ThreadingHTTPServer(('127.0.0.1',8766),Lab)
 threading.Thread(target=srv.serve_forever,daemon=True).start()
 return srv
if __name__=='__main__':ThreadingHTTPServer(('127.0.0.1',8766),Lab).serve_forever()
