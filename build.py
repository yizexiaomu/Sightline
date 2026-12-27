"""Build the Forge 1.20.1 client jar. Requires JDK 21+ and Python 3.10+."""
from pathlib import Path
import concurrent.futures, hashlib, json, os, re, shutil, subprocess, sys, tempfile, urllib.request, zipfile
ROOT = Path(__file__).resolve().parent
CACHE = ROOT / '.external'
BUILD = ROOT / 'build'
PINS = json.loads((ROOT / 'pins133.json').read_text(encoding='utf-8'))
TARGETS = PINS['targets']
JAVA = Path(os.environ['JAVA_HOME']) / 'bin' if os.environ.get('JAVA_HOME') else None
def tool(name):
    return str(JAVA / (name+'.exe' if os.name=='nt' else name)) if JAVA else name
def run(args, log=None):
    if log:
        with log.open('wb') as f:
            r=subprocess.run(list(map(str,args)),cwd=ROOT,stdout=f,stderr=subprocess.STDOUT)
        if r.returncode: raise RuntimeError(log.read_text(errors='replace')[-2400:])
    else:
        subprocess.run(list(map(str,args)),cwd=ROOT,check=True)
def fetch(name):
    p=CACHE/name
    spec=PINS['files'][name]
    def valid(path):return path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest()==spec['sha256']
    if valid(p):return
    urls=[spec['url']]
    if os.environ.get('SIGHTLINE_MAVEN_MIRROR'):
        for base in ('https://maven.minecraftforge.net/','https://maven.neoforged.net/releases/','https://libraries.minecraft.net/'):
            if urls[0].startswith(base):
                urls.insert(0,os.environ['SIGHTLINE_MAVEN_MIRROR'].rstrip('/')+'/'+urls[0][len(base):]);break
    part=p.with_suffix(p.suffix+'.part')
    for url in urls:
        try:
            req=urllib.request.Request(url,headers={'User-Agent':'Sightline-build/1.1'})
            with urllib.request.urlopen(req,timeout=90) as src,part.open('wb') as out:shutil.copyfileobj(src,out)
            if valid(part):part.replace(p);return
        except OSError as e: print(name,e)
    raise ValueError('Missing or invalid pinned dependency: '+name)
def fart(src,dst,mapping,log,reverse=False,lib=None):
    args=[tool('java'),'-Xmx1400m','-jar',CACHE/'fart106.jar','--input',src,'--output',dst,'--map',mapping,'--threads','4']
    if reverse:args+=['--reverse','--ann-fix','--ids-fix','--src-fix','--record-fix','--strip-sigs']
    if lib:args+=['--lib',lib]
    run(args,log)
def prepare(versions):
    with zipfile.ZipFile(CACHE/'create-1.20.1-6.0.8.jar') as jar:
        fw=jar.read('META-INF/jarjar/flywheel-forge-1.20.1-1.0.5.jar')
    if hashlib.sha256(fw).hexdigest()!='316ca250f19244956b5f0cd75329309ea65a77b4b8da854389b6a9222e7f427c':
        raise ValueError('Flywheel does not match the tested version')
    (BUILD/'flywheel.jar').write_bytes(fw)
    for v in versions:
        named=BUILD/(v+'-named.jar')
        if not named.exists():fart(CACHE/(v+'-obf.jar'),named,CACHE/(v+'.txt'),BUILD/(v+'-names.log'),True)
    if '120' in versions:
        with zipfile.ZipFile(CACHE/'mcp_config-1.20.1-20230612.114412.zip') as jar:
            (BUILD/'joined.tsrg').write_bytes(jar.read('config/joined.tsrg'))
        run([tool('java'),'-cp',CACHE/'srgutils-0.5.10.jar',ROOT/'GenerateMappings.java',CACHE/'120.txt',BUILD/'joined.tsrg',BUILD/'moj2srg.tsrg'])
def map_annotations(text):
    # FART remaps JVM members, but Mixin selectors are literal strings.
    # Limit changes to the exact renderer targets in 1.20.1.
    for name,srg in [('setBlockState','m_6978_'),('onChunkLoaded','m_171649_'),('unload','m_104665_'),('drop','m_104455_'),('updateViewRadius','m_104416_'),('upload','m_231221_'),('renderLevel','m_109599_'),('renderChunkLayer','m_172993_'),('render','m_112267_'),('shouldRender','m_114397_')]:
        text=text.replace('method = "'+name+'"', 'method = "'+srg+'"')
    text=text.replace(';getBuffer(Lnet/minecraft/client/renderer/RenderType;', ';m_112807_(Lnet/minecraft/client/renderer/RenderType;')
    text=text.replace(';draw()V',';m_166882_()V').replace('@Invoker("getIndexType")', '@Invoker("m_231231_")')
    return text.replace(';getCompiledChunk()L',';m_112835_()L')
def archive(dest,files):
    with zipfile.ZipFile(dest,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=9) as f:
        for name in sorted(files,key=lambda n:(n!='META-INF/MANIFEST.MF',n)):
            entry=zipfile.ZipInfo(name,(2026,1,1,0,0,0));entry.compress_type=zipfile.ZIP_DEFLATED
            f.writestr(entry,files[name])
def name_for(k):
    return 'sightline-1.0.1+mc'+('1.20.1' if k.endswith('120') else '1.21.1')+'-'+('neoforge' if k.startswith('neo') else 'forge')+'.jar'
def compile_mod(k):
    v=k[-3:]; level='17' if v=='120' else '21'; named=BUILD/(v+'-named.jar')
    layers=[ROOT/'shared']+[ROOT/mod/part for mod in ('ui','render') for part in ('common','mc'+v,k)]
    files={}; sources={}
    for layer in layers:
        for f in (layer/'java').rglob('*.java'):
            text=f.read_text(encoding='utf-8-sig')
            sources[f.relative_to(layer/'java')]=map_annotations(text) if v=='120' and 'mixin' in f.parts and not f.name.startswith(('Flywheel','Embeddium','Contraption','Colorwheel','EarlyVisual','FastBlock','WallShadow','WallCaster','SuperResolution','ShaderOpt','GpuDepth','ChestFast')) else text
        for f in (layer/'resources').rglob('*'):
            if f.is_file():files[f.relative_to(layer/'resources').as_posix()]=f.read_bytes()
    with tempfile.TemporaryDirectory(dir=BUILD) as temp:
        tmp=Path(temp);classes=tmp/'classes';classes.mkdir()
        for path,text in sources.items():
            p=tmp/path;p.parent.mkdir(exist_ok=True,parents=True);p.write_text(text,encoding='utf-8')
        cp=os.pathsep.join(map(str,[named,BUILD/"flywheel.jar"]+[CACHE/f for f in TARGETS[k]]))
        run([tool('javac'),'--release',level,'-encoding','UTF-8','-proc:none','-g','-classpath',cp,'-d',classes]+[tmp/p for p in sources],BUILD/(k+'-javac.log'))
        code={p.relative_to(classes).as_posix():p.read_bytes() for p in classes.rglob('*.class')}
        if v=='120':
            archive(tmp/'raw.jar',code)
            fart(tmp/'raw.jar',tmp/'mapped.jar',BUILD/'moj2srg.tsrg',BUILD/(k+'-remap.log'),lib=named)
            with zipfile.ZipFile(tmp/'mapped.jar') as z:code={n:z.read(n) for n in z.namelist() if n.endswith('.class')}
        files.update(code)
    cfg={'required':True,'minVersion':'0.8.5','package':'dev.sightline.mixin','compatibilityLevel':'JAVA_'+level,
         'client':['ChunkMutationMixin','ColumnMutationMixin','CacheMutationMixin','WorldMixin','TerrainMixin','BufferMixin','EntityMixin','BlockEntityMixin'],'injectors':{'defaultRequire':1}}
    cfg['plugin']='dev.sightline.RendererPlugin'
    cfg['client']+=['EmbeddiumTerrainMixin','EmbeddiumMeshMixin','EmbeddiumStorageMixin',
                    'FlywheelFrameMixin','FlywheelStorageAccess','FlywheelHandleMixin',
                    'FlywheelGpuSourceMixin','FlywheelGpuDispatchMixin',
                    'FlywheelContraptionMixin','FlywheelInstancedDrawMixin']
    cfg['client']+=['ColorwheelHandleMixin','ColorwheelDrawMixin','ColorwheelDrawInstancesMixin',
                    'ColorwheelDrawEngineMixin','ColorwheelDrawEmbeddingAccess','ColorwheelDrawProgramMixin',
                    'ColorwheelDrawPositionMixin','EmbeddiumIndexMixin']
    cfg['client']+=['ColorwheelFastSubmitMixin','ColorwheelFastCompactionMixin','EarlyVisualFrameMixin',
                    'FlywheelStorageRevisionMixin','FastBlockArrayMixin']
    cfg['client']+=['WallShadowPipelineMixin','WallShadowMatrixMixin','WallShadowImageMixin','WallCasterMixin','SuperResolutionScaleMixin','SuperResolutionFilterMixin','SuperResolutionCaptureMixin',
                    'SuperResolutionFlipMixin','SuperResolutionFsrMixin','SuperResolutionUploadMixin',
                    'SuperResolutionSourceMixin','SuperResolutionProgramMixin']
    cfg['client']+=['ChestFastMixin','GpuDepthMixin','FlywheelKineticTintMixin','ShaderOptIncludeMixin','ShaderOptComputeMixin','ShaderOptProgramMixin']
    for mixin in cfg['client']:
        if 'dev/sightline/mixin/'+mixin+'.class' not in code: raise ValueError('Missing mixin '+mixin)
    files['sightline.mixins.json']=(json.dumps(cfg,indent=2)+'\n').encode()
    mf=['Manifest-Version: 1.0','Implementation-Title: Sightline','Implementation-Version: 1.0.1','Implementation-Vendor: Sightline contributors','Automatic-Module-Name: dev.sightline','FMLModType: MOD']
    if k!='neo121':mf+=['MixinConfigs: sightline.mixins.json']
    files['META-INF/MANIFEST.MF']=('\r\n'.join(mf)+'\r\n\r\n').encode()
    files['LICENSE']=(ROOT/'LICENSE').read_bytes()
    jar=BUILD/'libs'/name_for(k); archive(jar,files)
    print(jar.name,len(code),'classes',hashlib.sha256(jar.read_bytes()).hexdigest(),flush=True)
if __name__=='__main__':
    targets=sys.argv[1:] or list(TARGETS)
    if any(k not in TARGETS for k in targets):sys.exit('Targets: '+', '.join(TARGETS))
    versions=sorted({k[-3:] for k in targets})
    CACHE.mkdir(exist_ok=True);(BUILD/'libs').mkdir(exist_ok=True,parents=True)
    names={f for k in targets for f in TARGETS[k]}|{'fart106.jar'}|{v+s for v in versions for s in ('-obf.jar','.txt')}
    if '120' in versions:names.update(['srgutils-0.5.10.jar','mcp_config-1.20.1-20230612.114412.zip'])
    with concurrent.futures.ThreadPoolExecutor(6) as e:list(e.map(fetch,sorted(names)))
    prepare(versions)
    with concurrent.futures.ThreadPoolExecutor(2) as e:list(e.map(compile_mod,targets))
