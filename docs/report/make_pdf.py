"""Markdown report -> PDF using macOS WebKit. Needs: pip install markdown pyobjc-framework-WebKit.
Run: python -B docs/report/make_pdf.py  (writes docs/report/report.pdf). Math is a simple text rendering."""
import re, sys, time
from pathlib import Path
import markdown
HERE = Path(__file__).resolve().parent

def math_inline(s):
    s = re.sub(r"\\(?:operatorname|mathrm|text)\{([^}]*)\}", r"\1", s)
    s = s.replace(r"\qquad", "&emsp;").replace(r"\,", " ")
    s = re.sub(r"_\{([^}]*)\}", r"<sub>\1</sub>", s); s = re.sub(r"\^\{([^}]*)\}", r"<sup>\1</sup>", s)
    s = re.sub(r"_(\w)", r"<sub>\1</sub>", s); s = re.sub(r"\^(\w)", r"<sup>\1</sup>", s)
    return s.replace("{", "").replace("}", "")

text = (HERE / "report.md").read_text()
text = re.sub(r"\$\$\n(.*?)\n\$\$", lambda m: '\n<div class="eq"><i>' + math_inline(m.group(1)).replace("\n", "<br>") + "</i></div>\n", text, flags=re.S)
text = re.sub(r"(?<![\\$])\$([^$\n]+)\$", lambda m: "<i>" + math_inline(m.group(1)) + "</i>", text)
body = markdown.markdown(text, extensions=["tables", "footnotes", "md_in_html"])
css = """@page{size:A4;margin:18mm}body{font-family:'PingFang SC','Hiragino Sans GB',sans-serif;font-size:10.5pt;line-height:1.65;color:#172E46}
h1{font-size:20pt;text-align:center}h2{font-size:15pt;border-bottom:1px solid #999;padding-bottom:3px;margin-top:22px}h3{font-size:12pt;margin-top:14px}
table{border-collapse:collapse;margin:8px auto;font-size:9.5pt}td,th{border:1px solid #888;padding:3px 8px}th{background:#eef2f7}
img{display:block;max-width:100%;margin:8px auto;max-height:95mm}.eq{text-align:center;margin:8px 0}.footnote{font-size:8.5pt;color:#444}
h2,h3{page-break-after:avoid}img,table{page-break-inside:avoid}a{color:#315D9C;text-decoration:none}code{font-size:9pt}"""
html = f"<html><head><meta charset='utf-8'><style>{css}</style></head><body>{body}</body></html>"
(HERE / "report.html").write_text(html)

import objc
from Foundation import NSURL, NSObject, NSRunLoop, NSDate, NSMakeRect
from AppKit import NSApplication, NSPrintInfo, NSPrintOperation, NSPrintSaveJob, NSPrintJobDisposition, NSPrintJobSavingURL, NSWindow
import WebKit
done = {"ok": False}
class Del(NSObject):
    def webView_didFinishLoadForFrame_(self, wv, frame): done["ok"] = True
NSApplication.sharedApplication()
view = WebKit.WebView.alloc().initWithFrame_frameName_groupName_(NSMakeRect(0, 0, 680, 900), None, None)
win = NSWindow.alloc().initWithContentRect_styleMask_backing_defer_(NSMakeRect(0, 0, 680, 900), 1, 2, False)
win.setContentView_(view)
d = Del.alloc().init(); view.setFrameLoadDelegate_(d)
view.mainFrame().loadHTMLString_baseURL_(html, NSURL.fileURLWithPath_(str(HERE) + "/"))
end = time.time() + 60
while not done["ok"] and time.time() < end: NSRunLoop.currentRunLoop().runUntilDate_(NSDate.dateWithTimeIntervalSinceNow_(0.1))
for _ in range(30): NSRunLoop.currentRunLoop().runUntilDate_(NSDate.dateWithTimeIntervalSinceNow_(0.1))  # images
out = HERE / "report.pdf"
info = NSPrintInfo.sharedPrintInfo().copy()
info.setJobDisposition_(NSPrintSaveJob); info.dictionary()[NSPrintJobSavingURL] = NSURL.fileURLWithPath_(str(out))
info.setTopMargin_(40); info.setBottomMargin_(40); info.setLeftMargin_(40); info.setRightMargin_(40)
op = view.mainFrame().frameView().printOperationWithPrintInfo_(info)
op.setShowsPrintPanel_(False); op.setShowsProgressPanel_(False)
print("print ok" if op.runOperation() else "print failed", out)
