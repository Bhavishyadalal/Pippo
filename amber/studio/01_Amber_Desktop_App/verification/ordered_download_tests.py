"""Offline regression tests. Uses original generated sine-wave audio, no music-service calls."""
import ast, pathlib, sys, types, unittest, tempfile, shutil, wave, io, math, struct, subprocess, re, threading, concurrent.futures
from unittest.mock import Mock
ROOT=pathlib.Path(__file__).resolve().parent.parent
source=ROOT/'amber_music.py'
tree=ast.parse(source.read_text())
tree.body=[n for n in tree.body if not isinstance(n,ast.ImportFrom) or n.module not in ('flask','Crypto.Cipher','Crypto.Util.Padding')]
m=types.ModuleType('amber_export_test');sys.modules[m.__name__]=m;exec(compile(tree,str(source),'exec'),m.__dict__)
ff=shutil.which('ffmpeg')
track={'id':'saavn-dGVzdA','title':'Original test tone','artist':'Amber test','seconds':1}
mem=io.BytesIO()
with wave.open(mem,'wb') as w:
 w.setparams((1,2,8000,0,'NONE','not compressed'))
 w.writeframes(b''.join(struct.pack('<h',int(1000*math.sin(2*math.pi*440*i/8000))) for i in range(8000)))
WAV=mem.getvalue()
class Response:
 def __init__(self,blob,status=200,length=None,kind='audio/wav'):
  self.blob=blob;self.status=status;self.headers={'Content-Type':kind,'Content-Length':str(len(blob) if length is None else length)};self.closed=False
 def chunks(self):
  yield self.blob[:500];yield self.blob[500:]
 def close(self):self.closed=True
class Music:
 def __init__(self,mode=None):self.calls=[];self.mode=mode or {};self.responses=[];self.configs=[]
 def select(self,t,c,exclude,refresh,requested):
  self.calls.append(requested);self.configs.append(c)
  if self.mode.get(requested)=='missing':return None
  if self.mode.get(requested)=='exception':raise RuntimeError()
  return m.Stream(requested,requested,'https://example.invalid/audio',{},'Fixture',seconds=1,mime='audio/wav')
 def open_stream(self,s,r):
  mode=self.mode.get(s.provider)
  if mode=='http':res=Response(b'',403)
  elif mode=='truncated':res=Response(WAV,length=len(WAV)+100)
  elif mode=='invalid':res=Response(b'not audio')
  elif mode=='html':res=Response(b'<html>',kind='text/html')
  else:res=Response(WAV)
  self.responses.append(res);return res,res.status,res.chunks
@unittest.skipUnless(ff,'ffmpeg required for fixture conversion')
class ExportTests(unittest.TestCase):
 def setUp(self):
  self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.root=pathlib.Path(self.temp.name);self.events=[]
 def go(self,music,fmt='m4a',t=track,stop=lambda:False,existing=lambda:None):
  dest=self.root/('Original ['+t['id']+'].'+fmt)
  path,meta=m.ordered_audio_export(music,t,{'provider_quality':{'jiosaavn':'low'}},dest,fmt,ff,True,lambda **kw:self.events.append(kw),stop,existing)
  self.assertTrue(path.is_file());self.assertEqual(m.export_info(path)['provider'],meta['provider']);self.assertFalse(list(self.root.glob('.amber-audio-*')))
  subprocess.run([ff,'-v','error','-i',str(path),'-f','null','-'],check=True,capture_output=True)
  return path,meta
 def test_primary_and_quality(self):
  music=Music();_,meta=self.go(music);self.assertEqual(music.calls,['jiosaavn']);self.assertEqual(meta['provider'],'jiosaavn');self.assertEqual(music.configs[0]['provider_quality'],{'jiosaavn':'low'});self.assertTrue(all(r.closed for r in music.responses))
 def test_missing_primary(self):
  music=Music({'jiosaavn':'missing'});_,meta=self.go(music);self.assertEqual(music.calls,['jiosaavn','youtube']);self.assertEqual(meta['provider'],'youtube')
 def test_http_fallback(self):
  music=Music({'jiosaavn':'http'});self.assertEqual(self.go(music)[1]['provider'],'youtube');self.assertTrue(all(r.closed for r in music.responses))
 def test_truncated_fallback(self):self.assertEqual(self.go(Music({'jiosaavn':'truncated'}))[1]['provider'],'youtube')
 def test_invalid_audio_fallback(self):self.assertEqual(self.go(Music({'jiosaavn':'invalid'}))[1]['provider'],'youtube')
 def test_html_fallback(self):self.assertEqual(self.go(Music({'jiosaavn':'html'}))[1]['provider'],'youtube')
 def test_all_fail_cleanup(self):
  with self.assertRaises(RuntimeError):self.go(Music({'jiosaavn':'truncated','youtube':'http'}))
  self.assertEqual(list(self.root.iterdir()),[])
 def test_mp3(self):self.assertEqual(self.go(Music(),'mp3')[0].suffix,'.mp3')
 def test_opus(self):self.assertEqual(self.go(Music(),'opus')[0].suffix,'.opus')
 def test_cancel_before(self):
  with self.assertRaises(m.ExportInterrupted):self.go(Music(),stop=lambda:True)
  self.assertEqual(list(self.root.iterdir()),[])
 def test_cancel_during_transfer(self):
  with self.assertRaises(m.ExportInterrupted):self.go(Music(),stop=lambda:any(x.get('stage','').startswith('Downloading') for x in self.events))
  self.assertEqual(list(self.root.iterdir()),[])
 def test_reuse_existing(self):
  p,_=self.go(Music());music=Music();self.go(music,existing=lambda:p);self.assertEqual(music.calls,[])
 def test_concurrent_same_id(self):
  music=Music();dest=self.root/('Original ['+track['id']+'].m4a')
  def task():return m.ordered_audio_export(music,track,{},dest,'m4a',ff,False,lambda **kw:None,existing=lambda:dest if dest.exists() else None)
  with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool: result=[f.result() for f in [pool.submit(task),pool.submit(task)]]
  self.assertEqual(result[0][0],result[1][0]);self.assertEqual(music.calls,['jiosaavn'])
 def test_reject_live_and_bad_ids(self):
  for t in [{**track,'live':True},{**track,'id':'../evil'}]:
   with self.assertRaises(ValueError):self.go(Music(),t=t)
 def test_progress_stages(self):
  self.go(Music());stages=[e.get('stage') for e in self.events];self.assertIn('Resolving JioSaavn',stages);self.assertIn('Downloading JioSaavn',stages);self.assertIn('Verifying audio',stages)
class WiringTests(unittest.TestCase):
 def setUp(self):
  entry=next(ROOT.glob('amber_app.py'),None) or ROOT/'amber_studio.py';self.tree=ast.parse(entry.read_text());self.src=entry.read_text();self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup)
  nodes=[n for n in self.tree.body if isinstance(n,ast.FunctionDef) and n.name in ('sanitize_filename','_is_finished_media','find_download','_authorized_track','_download_path') or isinstance(n,ast.Assign) and any(isinstance(k,ast.Name) and k.id in ('MEDIA_EXTS','_TEMP_SUFFIXES','_ID_TAG_RE','_INTERMEDIATE_RE') for k in n.targets)]
  self.ns={'re':re,'Path':pathlib.Path,'DOWNLOAD_ID':m.DOWNLOAD_ID,'DOWNLOADS_DIR':pathlib.Path(self.temp.name),'track_data':m.track_data}
  exec(compile(ast.Module(body=nodes,type_ignores=[]),str(entry),'exec'),self.ns)
 def test_save_id_and_find(self):
  p=self.ns['_download_path'](track['id'],track['title'],'m4a');p.write_bytes(WAV);self.assertEqual(self.ns['find_download'](track['id']),p);self.assertIsNone(self.ns['find_download'](track['id'],'mp3'));self.assertIsNone(self.ns['find_download']('../bad'))
 def test_permission_and_local_rejected(self):
  fn=self.ns['_authorized_track'];self.assertIsNone(fn({'track':track},track['id']));self.assertIsNone(fn({'track':{**track,'catalog':'local'},'authorized':True},track['id']));self.assertEqual(fn({'track':track,'authorized':True},track['id'])['artist'],track['artist'])
 def test_incomplete_hidden(self):
  p=self.ns['DOWNLOADS_DIR']/('Incomplete ['+track['id']+'].m4a.part');p.write_bytes(WAV);self.assertIsNone(self.ns['find_download'](track['id']))
 def test_both_routes_delegate(self):
  funcs={n.name:ast.unparse(n) for n in self.tree.body if isinstance(n,ast.FunctionDef)}
  self.assertIn('_ordered_save(',funcs['run_download']);self.assertIn('_ordered_save(',funcs['_vd_ordered_audio']);self.assertIn('_vd_ordered_audio(job)',funcs['_vd_run'])
if __name__=='__main__':unittest.main(verbosity=2)
