"""Offline integration checks for the optional desktop resolver and ordered export."""
import concurrent.futures, json, pathlib, subprocess, unittest
from unittest.mock import patch
import redesign_policy_tests as policy
import ordered_download_tests as export
m=policy.m
class EngineTests(unittest.TestCase):
 def setUp(self):
  self.calls=[]; self.answers={}; self.track=m.track_data({'id':'abcdefghijk','title':'Original fixture','artist':'Fixture','seconds':1})
  self.music=m.AmberMusic(lambda:{},lambda _:None,lambda i,q:self.info('yt-dlp',i,q),lambda _:[],lambda _:[],lambda:[],lambda _:None)
  self.patches=[patch.object(m,'desktop_bridge_location',return_value=('java',pathlib.Path('fixture'))),patch.object(m,'desktop_engine_info',side_effect=self.info),patch.object(m,'saavn_stream',side_effect=lambda t,q:self.saavn(q))]
  for p in self.patches:p.start();self.addCleanup(p.stop)
 def info(self,engine,ident,q):
  self.calls.append((engine,q)); a=self.answers.get(engine,True)
  if isinstance(a,Exception):raise a
  if isinstance(a,dict):return a
  return {'url':'https://media.googlevideo.com/audio','ext':'m4a','acodec':'mp4a','duration':1,'http_headers':{},'abr':128} if a else None
 def saavn(self,q):
  self.calls.append(('jiosaavn',q))
  return m.Stream('jiosaavn','JioSaavn','https://example.invalid/audio',{},'fixture') if self.answers.get('jiosaavn',False) else None
 def select(self,exclude=(),requested=None,refresh=True,config=None):return self.music.select(self.track,config or {},set(exclude),refresh,requested)
 def test_primary_order(self):
  self.answers['jiosaavn']=True;self.assertEqual(self.select().provider,'jiosaavn');self.assertEqual(self.calls,[('jiosaavn','high')])
 def test_innertubex_first(self):self.assertEqual(self.select().engine,'innertubex');self.assertEqual([x[0] for x in self.calls],['jiosaavn','innertubex'])
 def test_classic_fallback(self):self.answers['innertubex']=None;self.assertEqual(self.select().engine,'classic')
 def test_final_fallback(self):
  self.answers.update(innertubex=RuntimeError(),classic=None);self.assertEqual(self.select().engine,'yt-dlp');self.assertEqual([x[0] for x in self.calls],['jiosaavn','innertubex','classic','yt-dlp'])
 def test_no_bridge(self):
  with patch.object(m,'desktop_bridge_location',return_value=None):self.assertEqual(self.select().engine,'yt-dlp');self.assertEqual(self.calls,[('jiosaavn','high'),('yt-dlp','high')])
 def test_invalid_engine_url(self):self.answers['innertubex']={'url':'https://googlevideo.com.evil.invalid/audio'};self.assertEqual(self.select().engine,'classic')
 def test_recover_after_inner_failure(self):self.assertEqual(self.select(exclude=['jiosaavn','innertubex']).engine,'classic');self.assertEqual(self.calls,[('classic','high')])
 def test_recover_after_classic_failure(self):self.assertEqual(self.select(exclude=['jiosaavn','innertubex','classic']).engine,'yt-dlp')
 def test_manual_youtube(self):self.assertEqual(self.select(requested='youtube').engine,'innertubex');self.assertEqual(self.calls,[('innertubex','high')])
 def test_exhausted(self):self.assertIsNone(self.select(exclude=['jiosaavn','innertubex','classic','yt-dlp']));self.assertEqual(self.calls,[])
 def test_quality(self):self.select(config={'provider_quality':{'youtube':'low'}});self.assertEqual(self.calls[-1],('innertubex','low'))
 def test_retry_not_cached_as_preferred(self):
  self.answers['innertubex']=None;self.assertEqual(self.select(requested='youtube',refresh=False).engine,'classic');self.answers['innertubex']=True;self.assertEqual(self.select(requested='youtube',refresh=False).engine,'innertubex')
 def test_live_skips_bridge(self):self.track['live']=True;self.assertEqual(self.select().engine,'yt-dlp')
 def test_status(self):
  with patch.object(m,'desktop_bridge_location',return_value=None):self.assertEqual([x['available'] for x in self.music.view_settings(m.defaults())['youtube_engines']],[False,False,True])
class BridgeBoundaryTests(unittest.TestCase):
 def test_process_validation(self):
  info={'video_id':'abcdefghijk','engine':'classic','url':'https://media.googlevideo.com/audio','ext':'m4a','http_headers':{'User-Agent':'fixture','Cookie':'secret','Range':'bytes=0-1','Referer':'bad\r\nheader'}}
  with patch.object(m,'desktop_bridge_location',return_value=('java',pathlib.Path('fixture'))),patch.object(m.subprocess,'run',return_value=subprocess.CompletedProcess([],0,json.dumps(info).encode(),b'')) as run:
   out=m.desktop_engine_info('classic','abcdefghijk','high');self.assertEqual(out['http_headers'],{'User-Agent':'fixture'});self.assertEqual(run.call_args.kwargs['timeout'],7)
   self.assertIsNone(m.desktop_engine_info('classic','../bad','high'))
 def test_invalid_response(self):
  with patch.object(m,'desktop_bridge_location',return_value=('java',pathlib.Path('fixture'))),patch.object(m.subprocess,'run',return_value=subprocess.CompletedProcess([],0,b'not json',b'')):
   self.assertIsNone(m.desktop_engine_info('innertubex','abcdefghijk','high'))
 def test_timeout(self):
  with patch.object(m,'desktop_bridge_location',return_value=('java',pathlib.Path('fixture'))),patch.object(m.subprocess,'run',side_effect=subprocess.TimeoutExpired('java',12)):
   self.assertIsNone(m.desktop_engine_info('innertubex','abcdefghijk','high'))
@unittest.skipUnless(export.ff,'FFmpeg required')
class ExportEngineTests(unittest.TestCase):
 def test_transfer_failure_advances_engine(self):
  import tempfile
  mm=export.m;calls=[];events=[]
  class Music:
   def select(self,t,c,exclude,refresh,requested):
    calls.append((requested,set(exclude)))
    if requested=='jiosaavn':return None
    engine=next((x for x in mm.YOUTUBE_ENGINES if x not in exclude),None)
    return mm.Stream('youtube','YouTube Music · '+mm.ENGINE_NAMES[engine],'https://example.invalid/audio',{},'Fixture',seconds=1,mime='audio/wav',engine=engine) if engine else None
   def open_stream(self,s,r):
    res=export.Response(b'bad audio' if s.engine!='yt-dlp' else export.WAV);return res,res.status,res.chunks
  with tempfile.TemporaryDirectory() as tmp:
   path=pathlib.Path(tmp)/'fixture.m4a';_,meta=mm.ordered_audio_export(Music(),export.track,{},path,'m4a',export.ff,False,lambda **kw:events.append(kw));self.assertEqual(meta['engine'],'yt-dlp');self.assertEqual(mm.export_info(path)['engine'],'yt-dlp');self.assertEqual(calls,[('jiosaavn',set()),('youtube',set()),('youtube',{'innertubex'}),('youtube',{'innertubex','classic'})]);self.assertFalse(list(path.parent.glob('.amber-audio-*')))
if __name__=='__main__':unittest.main(verbosity=2)
