# 测试网站，在构建服务器上运行，模拟器里的地址是 http://10.0.2.2:8099 。用法：server.py <本目录>
# /search /book /text 用脚本延迟生成内容；/redirect 跳转；/sniff 加载音频；/gbk 用来换成书源给的内容；
# /verify 点按钮后种 Cookie；/feed 搜 fail 时返回 500；/search2 /book2 /text2 /api/comments 给「段评测试」；/feed /art 给「订阅测试」；
# /search3 /book3 /book4 /text4 /captcha 给「边界测试」：搜 f 开头的词直接断开，搜 n 开头的都没有结果；/book3 的目录第二次才有；
# /<名字>.json 是要导入的测试源
import http.server, json, sys, time, urllib.parse
from datetime import datetime
HTML='<!doctype html><meta name=viewport content="width=device-width"><title>%s</title><body>%s'
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self,*a): print(datetime.now().strftime('%H:%M:%S'), self.command, self.path, '| Cookie:', self.headers.get('Cookie'), '| UA:', (self.headers.get('User-Agent') or '')[:60], '| X:', self.headers.get('X-Test'), flush=True)
    def out(self,body,ct='text/html; charset=utf-8',code=200,**h):
        self.send_response(code); b=body if isinstance(body,bytes) else body.encode()
        self.send_header('Content-Type',ct); self.send_header('Content-Length',str(len(b)))
        for k,v in h.items(): self.send_header(k.replace('_','-'),v)
        self.end_headers(); self.wfile.write(b)
    def do_POST(self): n=int(self.headers.get('Content-Length',0)); d=self.rfile.read(n); self.log_message(); self.out(HTML%('post','<div class=item><a href=/book>POST中文 '+urllib.parse.unquote(d.decode())+'</a></div><script>document.body.dataset.js="ran"</script>'),'text/html; charset=utf-8')
    # /dav/ 是能登录、能列目录，但是空间满了写不进去的 WebDAV；/davok/ 写得进去，但不保存
    def do_PROPFIND(self): self.rfile.read(int(self.headers.get('Content-Length',0))); self.log_message(); self.out('<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"></d:multistatus>','application/xml',207)
    def do_MKCOL(self): self.log_message(); self.out('',code=201)
    def do_PUT(self): self.rfile.read(int(self.headers.get('Content-Length',0))); self.log_message(); ok=self.path.startswith('/davok/'); self.out('' if ok else 'full',code=201 if ok else 507)
    def do_GET(self):
        self.log_message(); p=urllib.parse.urlparse(self.path); q=urllib.parse.parse_qs(p.query)
        ck=self.headers.get('Cookie') or ''
        if p.path in ('/source.json','/source2.json','/source3.json','/rss.json'): return self.out(open(sys.argv[1]+p.path,'rb').read(),'application/json')
        if p.path in('/bubble','/pic'):
            import zlib,struct
            w,h,c=(64,64,b'\xff\x90\x30') if p.path=='/bubble' else (160,90,b'\x30\x90\xff')
            ch=lambda k,d: struct.pack('>I',len(d))+k+d+struct.pack('>I',zlib.crc32(k+d))
            return self.out(b'\x89PNG\r\n\x1a\n'+ch(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+ch(b'IDAT',zlib.compress((b'\0'+c*w)*h))+ch(b'IEND',b''),'image/png')
        if p.path=='/feed':
            if q.get('q')==['fail']: return self.out('坏了',code=500)
            pg=int(q.get('page',['1'])[0]); k=q.get('s',['?'])[0]+q.get('q',[''])[0]
            return self.out(HTML%('列表','' if pg>3 else ''.join('<div class=a><a href=/art?k=%s&n=%d>%s 第%d条新闻标题比较长看看怎么换行</a><i>12-%02d</i>%s</div>'%(urllib.parse.quote(k),(pg-1)*8+i,k,(pg-1)*8+i,i,'<img src=/pic>' if i%2 else '') for i in range(1,9))))
        if p.path=='/art': return self.out(HTML%('文章','<div class=body><h1>文章 '+q.get('n',[''])[0]+'</h1><img src=/pic><p>'+'文章内容。'*60+'</p></div><p>不该出现的广告</p>'))
        # 搜 f、n 开头的词，哪个书源都没有结果；其中 f 开头的「边界测试」会出错
        k=q.get('q',[''])[0]
        if p.path in ('/search','/search2','/search3') and k[:1]=='n' or p.path in ('/search','/search2') and k[:1]=='f': return self.out(HTML%('搜索','没有'))
        if p.path=='/api/comments': return self.out(json.dumps({'list':['第一条段评','第二条段评 '+q.get('p',[''])[0]]},ensure_ascii=False),'application/json')
        if p.path=='/slow': time.sleep(2.5); return self.out('ok')
        if p.path=='/rv.js': return self.out('window.late=1','text/javascript')
        if p.path=='/book2': return self.out(HTML%('书','<h1>段评测试书</h1><ul>'+''.join('<li><a href=/text2?n=%d>第%d章 段评</a></li>'%(i,i) for i in range(1,4))+'</ul>'))
        if p.path=='/search2': return self.out(HTML%('搜','<div class=item><a href=/book2>段评测试书</a><i>作者乙</i></div>'))
        if p.path=='/search3':
            if k[:1]=='f': self.close_connection=True; return self.connection.close()
            return self.out(HTML%('搜',''.join('<div class=item><a href=/book%d>%s</a><i>作者丙</i></div>'%x for x in ((3,'缺目录的书'),(4,'四百章的书')))))
        if p.path=='/book3':
            H.toc=getattr(H,'toc',0)+1
            return self.out(HTML%('书','<h1>缺目录的书</h1><ul>'+('<li><a href=/text4?n=1>第1章 补上了</a></li>' if H.toc>3 else '')+'</ul>'))
        if p.path=='/book4': return self.out(HTML%('书','<h1>四百章的书</h1><ul>'+''.join('<li><a href=/text4?n=%d>第%d章 标题</a></li>'%(i,i) for i in range(1,401))+'</ul>'))
        if p.path=='/text4': return self.out(HTML%('章','<div id=c><p>这是第 '+q.get('n',[''])[0]+' 章的正文。</p>'+'<p>有广告词的一段文字。</p>'*30+'</div>'))
        if p.path=='/captcha':
            import zlib,struct,random
            w,h=200,70; c=bytes(random.choice((40,120,200)) for _ in range(3)); H.code=getattr(H,'code',0)+1
            ch=lambda k,d: struct.pack('>I',len(d))+k+d+struct.pack('>I',zlib.crc32(k+d))
            # 第几次取就画几条竖线，看得出有没有换图
            row=b''.join(c if x%20<8 and x//20<H.code else b'\xff\xff\xff' for x in range(w))
            return self.out(b'\x89PNG\r\n\x1a\n'+ch(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+ch(b'IDAT',zlib.compress((b'\0'+row)*h))+ch(b'IEND',b''),'image/png')
        if p.path=='/text2': return self.out('正文')
        if p.path=='/search': return self.out(HTML%('搜索','<div id=r></div><script>setTimeout(()=>{r.innerHTML="<div class=item><a href=/book>内核测试书 '+q.get('q',[''])[0]+'</a><i>作者甲</i></div>"},700)</script>'),Content_Security_Policy="script-src 'unsafe-inline'",Set_Cookie='sid=fromserver; Path=/')
        if p.path=='/book': return self.out(HTML%('书','<h1>内核测试书</h1><ul></ul><script>setTimeout(()=>{for(let i=1;i<4;i++)document.querySelector("ul").innerHTML+=`<li><a href=/text?n=${i}>第${i}章 测试</a></li>`},300)</script>'))
        if p.path=='/text': return self.out(HTML%('章','<div id=c></div><script>setTimeout(()=>{c.innerHTML="<p>第一段正文，来自网页脚本。</p><p>Cookie 是 "+document.cookie+"</p>"},400)</script>'))
        if p.path=='/redirect': return self.out('',code=302,Location='/text?n=9')
        if p.path=='/sniff': return self.out(HTML%('听','<audio src="/a/real-track.mp3?t=1" autoplay></audio><script>fetch("/api/other")</script>'))
        if p.path=='/csp': return self.out(HTML%('严格','<p id=c>CSP 页</p><p id=h>'+str(self.headers.get('X-Test'))+'|'+str(self.headers.get('User-Agent'))[:24]+'</p>'),Content_Security_Policy="default-src 'none'; script-src 'none'; require-trusted-types-for 'script'",X_Frame_Options='DENY')
        if p.path=='/gbk': return self.out((HTML%('原页','服务器原来的内容')).encode('gbk'),'text/html; charset=gbk')
        if p.path=='/verify':
            if 'ok=1' in ck: return self.out(HTML%('已通过','<h2>验证通过</h2>'))
            return self.out(HTML%('安全验证','<h2>请验证</h2><button style="font-size:22px;padding:14px" onclick="document.cookie=\'ok=1;path=/\';document.body.innerHTML=\'<h2>好了，点完成</h2>\'">我是人类</button><p>'+'长内容 '*200))
        self.out(b'',code=404)
http.server.ThreadingHTTPServer(('127.0.0.1',8099),H).serve_forever()
