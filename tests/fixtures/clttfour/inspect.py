from pathlib import Path
import re, sys
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
p = Path(r"work/magnetscope-014/tests/fixtures/clttfour/s1370-linux.html")
s=p.read_text("utf-8","replace")
m=re.search(r'<div class="result">(.*?)</div>\s*</div>',s,re.S)
print(m.group(1)[:2000] if m else 'no match')
