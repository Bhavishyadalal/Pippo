"""Offline tests for actual shared resolver and actual artwork proxy functions.
No external requests or audio service access; optional desktop dependencies are isolated.
"""
import ast, concurrent.futures, pathlib, sys, types, unittest, re
from unittest.mock import patch
from urllib.parse import urlparse
ROOT=pathlib.Path(__file__).parent.parent
source=ROOT/'amber_music.py'
tree=ast.parse(source.read_text())
tree.body=[n for n in tree.body if not isinstance(n,ast.ImportFrom) or n.module not in ('flask','Crypto.Cipher','Crypto.Util.Padding')]
m=types.ModuleType('amber_test');sys.modules[m.__name__]=m;exec(compile(tree,str(source),'exec'),m.__dict__)
class PolicyTests(unittest.TestCase):
 def setUp(self):
  self.raw={};self.music=m.AmberMusic(lambda:self.raw,lambda x:None,lambda *_:{},lambda *_:[],lambda *_:[],lambda:{},lambda _:None)
  self.track=m.track_data({'id':'abcdefghijk','title':'A recording','artist':'An artist','seconds':240})
  self.calls=[];self.available={'youtube':True,'jiosaavn':True}
  def result(ident,q):
   self.calls.append((ident,q));a=self.available[ident]
   if isinstance(a,Exception):raise a
   return m.Stream(ident,ident,'https://example.invalid/audio',{},'mock',seconds=240,artwork='https://c.saavncdn.com/a.jpg') if a else None
  def submit(fn,*args):
   f=concurrent.futures.Future()
   try:f.set_result(fn(*args))
   except Exception as e:f.set_exception(e)
   return f
  p=patch.object(m,'submit',submit);p.start();self.addCleanup(p.stop)
  p=patch.object(m,'saavn_stream',lambda t,q:result('jiosaavn',q));p.start();self.addCleanup(p.stop)
  self.music.youtube=lambda t,q,allow_local:result('youtube',q)
 def choose(self,config=None,exclude=(),requested=None,refresh=True):return self.music.select(self.track,config or self.music.settings(),set(exclude),refresh,requested)
 def test_default_order(self):self.assertEqual(self.choose().provider,'jiosaavn');self.assertEqual(self.calls,[('jiosaavn','high')])
 def test_fallback(self):
  self.available['jiosaavn']=False;self.assertEqual(self.choose().provider,'youtube');self.assertEqual([x[0] for x in self.calls],['jiosaavn','youtube'])
 def test_exception_fallback(self):
  self.available['jiosaavn']=RuntimeError();self.assertEqual(self.choose().provider,'youtube')
 def test_both_fail(self):
  self.available={'youtube':False,'jiosaavn':False};self.assertIsNone(self.choose());self.assertEqual(len(self.calls),2)
 def test_exclude_failed(self):self.assertEqual(self.choose(exclude=['jiosaavn']).provider,'youtube');self.assertEqual(self.calls,[('youtube','high')])
 def test_exclude_both(self):self.assertIsNone(self.choose(exclude=['jiosaavn','youtube']));self.assertEqual(self.calls,[])
 def test_manual(self):self.assertEqual(self.choose(requested='youtube').provider,'youtube');self.assertEqual(self.calls,[('youtube','high')])
 def test_manual_failure(self):self.available['youtube']=False;self.assertIsNone(self.choose(requested='youtube'));self.assertEqual(self.calls,[('youtube','high')])
 def test_unknown_provider(self):self.assertIsNone(self.choose(requested='flac-relay'));self.assertEqual(self.calls,[])
 def test_live(self):self.track['live']=True;self.assertEqual(self.choose().provider,'youtube')
 def test_old_configuration(self):
  c=m.normalize_config({'schema':2,'order':['flac-relay','youtube','jiosaavn'],'quality':'lossless','enabled':{'jiosaavn':False},'custom':[{'id':'bad'}],'fallback':False,'policy':'exclusive','preferred':'flac-relay','local_first':True,'provider_quality':{'flac-relay':'high','youtube':'lossless','jiosaavn':'low'}})
  self.assertEqual(c['order'],['jiosaavn','youtube']);self.assertEqual(c['quality'],'high');self.assertEqual(c['provider_quality'],{'jiosaavn':'low'});self.assertTrue(c['fallback']);self.assertFalse(c['local_first']);self.assertNotIn('custom',c);self.assertEqual(self.choose(c).provider,'jiosaavn')
 def test_independent_search_mode(self):self.assertEqual(self.choose(m.normalize_config({'mode':'youtube'})).provider,'jiosaavn')
 def test_quality_override(self):self.choose(m.normalize_config({'quality':'medium','provider_quality':{'jiosaavn':'low'}}));self.assertEqual(self.calls,[('jiosaavn','low')])
 def test_reset_quality(self):self.assertEqual(m.normalize_config({'provider_quality':{'jiosaavn':'global'}})['provider_quality'],{})
 def test_no_fallback_cache(self):
  self.available['jiosaavn']=False;self.assertEqual(self.choose(refresh=False).provider,'youtube');self.available['jiosaavn']=True;self.assertEqual(self.choose(refresh=False).provider,'jiosaavn')
 def test_preferred_cache(self):self.choose(refresh=False);self.choose(refresh=False);self.assertEqual(len(self.calls),1)
 def test_config_view(self):self.assertEqual([x['id'] for x in self.music.view_settings(self.music.settings())['modules']],['jiosaavn','youtube'])
 def test_corrupt_config(self):self.assertEqual(m.normalize_config({'mode':[],'quality':{},'provider_quality':{'jiosaavn':[]}}),m.defaults())
 def test_score_mismatch(self):self.assertEqual(m.score(self.track,{**self.track,'seconds':120}),0)
 def test_artwork_allowlist(self):
  self.assertEqual(m.artwork_url('http://c.saavncdn.com/a.jpg'),'https://c.saavncdn.com/a.jpg');self.assertEqual(m.artwork_url('//i.ytimg.com/a.jpg'),'https://i.ytimg.com/a.jpg');self.assertEqual(m.artwork_url([{'url':'https://c.saavncdn.com/a.jpg'}]),'https://c.saavncdn.com/a.jpg')
  for bad in ['https://saavncdn.com.evil.invalid/a','https://evil.invalid/a','https://c.saavncdn.com:81/a','file:///a','https://a:b@c.saavncdn.com/a',None]:self.assertEqual(m.artwork_url(bad),'')
 def test_bad_recommendations(self):self.assertEqual(m.mix_unique([None,42,[],[self.track]],2),[self.track])
 def test_art_candidates(self):
  entry=next(ROOT.glob('amber_app.py'),None) or ROOT/'amber_studio.py';t=ast.parse(entry.read_text());nodes=[n for n in t.body if isinstance(n,ast.FunctionDef) and n.name=='_art_candidates'];ns={'re':re,'urlparse':urlparse};sys.modules['amber_music']=m
  exec(compile(ast.Module(body=nodes,type_ignores=[]),str(entry),'exec'),ns);f=ns['_art_candidates'];self.assertEqual(f('https://c.saavncdn.com/a-150x150.jpg',True),['https://c.saavncdn.com/a-500x500.jpg','https://c.saavncdn.com/a-150x150.jpg']);self.assertEqual(f('https://invalid.example/a',True),[])
if __name__=='__main__':unittest.main(verbosity=2)
