"""Four-button choices for non-numeric answers, except written vocabulary translation."""
import copy,json,random,re
NAMES={'circle':'круг','circle_outline':'пустой круг','square':'квадрат','square_outline':'пустой квадрат','triangle':'треугольник','diamond':'ромб','star':'звезда','rectangle':'прямоугольник'}

def key(value):return value.casefold().replace('ё','е').strip()
def convert(modules):
    for module in modules:
        vocabulary=[q.get('expectedAnswer',q['options'][q['answer']]) for q in module['questions']]
        for q in module['questions']:
            if q.get('answerMode')=='number' or q.get('inputKind') in ['spelling','wordAssembly']:continue
            if module['id']=='english' and 'перевод' in q['prompt'].lower():continue
            expected=q.get('expectedAnswer',q['options'][q['answer']])
            numbers={'ноль':'0','один':'1','одна':'1','два':'2','две':'2','три':'3','четыре':'4','пять':'5'}
            if re.search(r'\bсколько\b',q['prompt'],re.IGNORECASE) and expected in numbers:
                q['answerMode']='number';q['expectedAnswer']=numbers[expected];q['acceptedAnswers']=[numbers[expected]];continue
            drawings=q.get('optionDrawings',[None]*len(q['options']))
            if module['id']=='vocabulary':
                choices=[expected]+[v for v in vocabulary if key(v)!=key(expected)][:3]
                drawings=[None]*len(choices);correct=0
            else:
                choices=q['options'].copy();correct=q['answer'];choices[correct]=expected
            # Drop indistinguishable alternatives while keeping the correct one.
            entries=[];seen=set()
            for index in [correct]+[i for i in range(len(choices)) if i!=correct]:
                label=choices[index];drawing=drawings[index] if index<len(drawings) else None
                identity=json.dumps(drawing,sort_keys=True) if drawing else key(label)
                if identity in seen:continue
                seen.add(identity);entries.append((label,drawing,index==correct))
            if any(e[1] for e in entries):
                base=next(e[1] for e in entries if e[1])
                candidates=[]
                if any('scale' in item for e in entries if e[1] for item in e[1]['items']):
                    tiny=copy.deepcopy(base);tiny['items'][0]['kind']='circle';tiny['items'][0]['scale']=.2;candidates.append(('очень маленький круг',tiny))
                for kind,name in NAMES.items():
                    model=copy.deepcopy(base);model['items'][0]['kind']=kind
                    label=' '.join(NAMES.get(x['kind'],'элемент') for x in model['items']);candidates.append((label,model))
                for label,model in candidates:
                    identity=json.dumps(model,sort_keys=True)
                    if identity not in seen:seen.add(identity);entries.append((label,model,False))
                    if len(entries)>=4:break
            else:
                if set(map(key,choices))=={'да','нет'}:
                    extra=['Верны оба ответа: «да» и «нет»','Оба ответа неверны']
                elif module['id']=='space':extra=['сверху','снизу','слева','справа','сверху слева','снизу справа']
                elif module['id']=='world' and 'группе' in q['prompt']:extra=['млекопитающие','птицы','рыбы','насекомые','пресмыкающиеся','земноводные']
                elif module['id']=='english' and expected in ['is','are','am']:extra=['be']
                elif module['id']=='reading_start' and len(expected)==1:extra=list('АБВГДЕЖЗИКЛМНОПРСТУФХЦЧШЩЭЮЯ')
                elif module['id']=='russian' and any(s in q['prompt'] for s in ['написание','написани','ошибку']):extra=[expected+expected[-1]*n for n in range(1,5)]
                elif module['id']=='vocabulary':extra=vocabulary
                else:extra=['Ни один из предложенных ответов','Все предложенные ответы верны','Ответ нельзя определить']
                for label in extra:
                    if key(label) in {key(x) for x in q.get('acceptedAnswers',[expected])}:continue
                    if key(label) in seen:continue
                    seen.add(key(label));entries.append((label,None,False))
                    if len(entries)>=4:break
            if len(entries)<4:raise ValueError('Not enough distinct choices: '+q['id'])
            entries=entries[:4];random.Random('grid:'+q['id']).shuffle(entries)
            q['options']=[e[0] for e in entries];q['answer']=next(i for i,e in enumerate(entries) if e[2]);q['answerMode']='choice'
            if any(e[1] for e in entries):q['optionDrawings']=[e[1] for e in entries]
            else:q.pop('optionDrawings',None)
            q['prompt']=q['prompt'].replace('Напиши перевод','Выбери перевод').replace('Напиши первую букву','Выбери первую букву').replace('Напиши множественное число','Выбери множественное число').replace('Впиши пропущенное слово','Выбери пропущенное слово').replace('Напиши слово с приставкой','Выбери слово с приставкой').replace('Напиши имя прилагательное','Выбери имя прилагательное')
            if module['id']=='perception' and q.get('drawing') and q.get('optionDrawings') and 'Как называется' in q['prompt']:q['prompt']='Выбери фигуру, как на образце.'
