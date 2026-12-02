from pathlib import Path
s=Path(r'work/magnetscope-014/src/org/magnetscope/app/MainActivity.java').read_text('utf-8')
print('sources.add count',s.count('sources.add('))
print('magic index',s.find('new MagicMeowSource()'))
print(s[s.find('new MagicMeowSource()')-120:s.find('new MagicMeowSource()')+120])
