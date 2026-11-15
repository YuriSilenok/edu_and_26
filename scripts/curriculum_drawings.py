"""Convert authored shape notation to Canvas scene data; no shape glyphs reach the UI."""
KINDS={'●':'circle','○':'circle_outline','■':'square','□':'square_outline','▲':'triangle','◆':'diamond','★':'star','▭':'rectangle','·':'marker','?':'question'}
NAMES={'●':'круг','○':'пустой круг','■':'квадрат','□':'пустой квадрат','▲':'треугольник','◆':'ромб','★':'звезда','▭':'прямоугольник'}
def label(value):
    for symbol,name in NAMES.items():value=value.replace(symbol,name)
    return value

def scene(value):
    if not any(s in value for s in NAMES):return None
    lines=value.split('\n');columns=max(map(len,lines));items=[];slots=1
    for row,line in enumerate(lines):
        slots=max(slots,sum(ch in KINDS for ch in line))
        for col,ch in enumerate(line):
            if ch in KINDS:items.append(dict(kind=KINDS[ch],x=col/(columns-1) if columns>1 else .5,y=row/(len(lines)-1) if len(lines)>1 else .5))
    return dict(items=items,columns=slots,rows=len(lines))

def convert(modules):
    for module in modules:
        for q in module['questions']:
            original=q['visual'];q['prompt']=label(q['prompt']);q['explanation']=label(q['explanation'])
            art=scene(original)
            if art:q['drawing']=art;q['visual']=''
            drawings=[]
            for option in q['options']:
                model=scene(option)
                if original=='sizes':
                    model=dict(items=[dict(kind='circle',x=.5,y=.5,scale=.35 if option.startswith('маленький') else .65 if option.startswith('средний') else 1)],columns=1,rows=1)
                if module['id']=='perception' and option in ['красный','синий','зелёный','жёлтый']:
                    model=dict(items=[dict(kind='circle',x=.5,y=.5,color={'красный':'#C62828','синий':'#185BCD','зелёный':'#228640','жёлтый':'#FFDC35'}[option])],columns=1,rows=1)
                drawings.append(model)
            if any(drawings):q['optionDrawings']=drawings
            if original=='sizes':q['visual']=''
            q['options']=[label(o) for o in q['options']]
