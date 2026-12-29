import json,unittest,urllib.request
import station,soak,assess
class Tests(unittest.TestCase):
 def test_duplicate_player_id(self):
  from run import index_ui
  surface='<node package="com.fongmi.android.tv" resource-id="app:id/player" class="android.view.View" clickable="true"/>'
  action=surface.replace('android.view.View','android.widget.TextView')
  self.assertNotIn('player',index_ui(surface))
  for pair in (surface+action,action+surface):
   ui=index_ui('<hierarchy>'+pair+'</hierarchy>')
   self.assertEqual(ui['player'].get('class'),'android.widget.TextView')
 def test_gate_unfinished(self):
  self.assertIn('unfinished',assess.assess({})['missing_or_flagged'])
 def test_empty(self):
  r=soak.assess_rows('player',[{'ev':'end','issues':[],'tried':[],'played':False}]*16)
  self.assertEqual((r['empty'],r['mode_evidence']),(16,0))
 def test_played(self):
  r=soak.assess_rows('player',[{'ev':'begin'},{'ev':'end','tried':[{'played':True}],'issues':['slow']},{'ev':'begin'}])
  self.assertEqual((r['film_tries'],r['incidents'],r['interrupted'],r['mode_evidence']),(1,1,1,1))
 def test_decoder(self):
  r={'decoder':{'before':'hard','after':'hard','tapped':True},'trials':[{'case':'after_decode','pattern_motion':True}]}
  tag='decoder_mode_change_and_motion'
  self.assertIn(tag,assess.assess(r)['missing_or_flagged'])
  r['decoder']['after']='soft'
  self.assertNotIn(tag,assess.assess(r)['missing_or_flagged'])
  r['trials'][0]['pattern_motion']=False
  self.assertIn(tag,assess.assess(r)['missing_or_flagged'])
 def test_memory(self):
  r=assess.assess({'samples':[{'main':{'pss_kib':4096},'site':{'pss_kib':2048}},{'main':{'pss_kib':1024},'site':{'pss_kib':3072}}]})
  self.assertEqual(r['sum_peak_MiB'],6)
 def test_stream_list(self):
  station.Lab.include_live=True
  server=station.serve()
  try:
   with urllib.request.urlopen('http://127.0.0.1:8766/config.json',timeout=3) as f:cfg=json.load(f)
   self.assertEqual(len(cfg['sites']),3)
   with urllib.request.urlopen(cfg['lives'][0]['url'].replace(station.ROOT,'http://127.0.0.1:8766'),timeout=3) as f:self.assertEqual(f.read().count(b'#EXTINF'),3)
  finally:
   server.shutdown();server.server_close();station.Lab.include_live=False
 def test_history(self):
  self.assertEqual(soak.assess_rows('history',[{'ev':'end','played':True,'againPlayed':False}])['mode_evidence'],0)
 def test_live(self):
  self.assertEqual(soak.assess_rows('live',[{'ev':'end','ok':0,'fail':2}])['mode_evidence'],0)
if __name__=='__main__':unittest.main()
