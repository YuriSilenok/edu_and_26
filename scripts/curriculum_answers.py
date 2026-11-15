"""Explicit open-answer keys while retaining authored option IDs for saved progress."""
import re

def convert(modules):
    for m in modules:
        for q in m['questions']:
            expected=q['options'][q['answer']]
            id=m['id'];prompt=q['prompt'];aliases=[]
            drawing_options=q.get('optionDrawings',[])
            correct_drawing=drawing_options[q['answer']] if drawing_options else None
            if id=='vocabulary':
                match=re.search(r':\s*(.+?)\.?$',prompt)
                if match:
                    expected=match.group(1).rstrip('.')
                    q['visual']=q['options'][q['answer']]
                    prompt='Как называется предмет или животное на картинке?'
                    synonyms={'кошка':['кот'],'собака':['пёс','пес'],'зонт':['зонтик'],'самолёт':['самолет'],'мороженое':['эскимо'],'часы':['наручные часы'],'корабль':['судно'],'мяч':['футбольный мяч'],'цветок':['ромашка']}
                    aliases=synonyms.get(expected,[])
            elif id=='perception' and correct_drawing and not any(x in prompt for x in ['самый большой','такая фигура','такие фигуры','таких фигур']):
                q['drawing']=correct_drawing
                if expected in ['красный','синий','зелёный','жёлтый']:
                    prompt='Какого цвета изображённый круг?'
                    aliases={'красный':['красного'],'синий':['синего'],'зелёный':['зелёного','зеленого'],'жёлтый':['жёлтого','желтого']}[expected]
                else:prompt='Как называется изображённая фигура?'
            if id=='perception' and correct_drawing and any(t in prompt for t in ['такая фигура','такие фигуры','таких фигур']):
                q['drawing']=correct_drawing;prompt='Сколько фигур изображено на образце?'
                expected=str(len(correct_drawing['items']))
            if id=='world' and prompt=='Что нужно растению для фотосинтеза?':
                prompt='Какой источник энергии нужен растению для фотосинтеза?';aliases=['солнечный свет']
            if id=='russian' and prompt=='Выбери правильное написание.':
                wrong=next(v for v in q['options'] if v!=expected)
                prompt=f'Исправь ошибку в слове «{wrong}».'
            # Visible contexts are retained where the original question was only unique among its words.
            if (id in ['sorting','russian'] and any(s in prompt for s in ['Какой предмет —','Какое животное —','Что относится','Какое слово —','Выбери имя прилагательное.'])):
                prompt+='\nСлова для задания: '+', '.join(q['options'])+'.'
            if id=='russian' and 'Выбери имя прилагательное.' in prompt:prompt=prompt.replace('Выбери имя прилагательное.','Напиши имя прилагательное из предложенных слов.')
            if id=='reading_start':prompt=prompt.replace('Выбери первую букву','Напиши первую букву').replace('Выбери слово из слогов','Составь слово из слогов')
            if id=='reading_start' and prompt=='Какое слово состоит из одного слога?':prompt+='\nСлова для задания: '+', '.join(q['options'])+'.'
            if id=='english':prompt=prompt.replace('Выбери перевод','Напиши перевод').replace('Вставь слово:','Впиши пропущенное слово:').replace('Выбери множественное число','Напиши множественное число')
            if id=='space':
                aliases={'сверху':['над','выше'],'снизу':['под','ниже'],'слева':['с левой стороны'],'справа':['с правой стороны'],'сверху слева':['слева сверху'],'сверху справа':['справа сверху'],'снизу слева':['слева снизу'],'снизу справа':['справа снизу']}.get(expected,[])
            if id=='world' and any(t in prompt for t in ['Кто кормит детёнышей','Что является частью растения','Какое животное — насекомое','Какая птица не умеет летать']):
                prompt+='\nСлова для задания: '+', '.join(q['options'])+'.'
            if id=='safety' and prompt=='Какой файл содержит программу для Windows?':prompt+='\nФайлы: '+', '.join(q['options'])+'.'
            if id=='russian' and prompt=='Выбери слово с приставкой.':prompt='Напиши слово с приставкой из списка: '+', '.join(q['options'])+'.'
            if id=='sorting' and correct_drawing and expected in ['круг','квадрат','треугольник','ромб','звезда']:prompt='Как называется фигура на образце?'
            if id=='world':aliases={'млекопитающие':['млекопитающее'],'птицы':['птица'],'рыбы':['рыба'],'насекомые':['насекомое'],'пресмыкающиеся':['пресмыкающееся','рептилия','рептилии']}.get(expected,aliases)
            if id=='science':aliases={'ньютоны':['ньютон','ньютонах','Н'],'омы':['ом','омах','Ом']}.get(expected,aliases)
            if id in ['reading','data']:
                aliases={'во вторник':['вторник'],'в понедельник':['понедельник'],'в субботу':['суббота','субботу'],'раньше':['до отправления'],'один':['1']}.get(expected,aliases)
            if id=='sorting':aliases={'фрукты':['фрукт'],'овощи':['овощ'],'инструменты':['инструмент'],'музыкальные инструменты':['музыкальный инструмент'],'школьные принадлежности':['школьная принадлежность']}.get(expected,[])
            numeric=re.fullmatch(r'-?\d+(?:[.,]\d+)?',expected) is not None
            one_word=re.fullmatch(r'[\w.\-]+',expected,re.UNICODE) is not None
            open_answer=numeric or one_word or id in ['space','sorting','data']
            # Shape matching asks the child to recognize a drawn pattern; keep the necessary visual choices.
            if id in ['attention','memory']:open_answer=False
            if id=='perception' and 'самый большой' in q['prompt']:open_answer=False
            if id=='russian' and ('Исправь ошибку в слове' in prompt or 'Как исправить написание' in prompt):
                q['inputKind']='spelling'
                wrong=re.search('«([^»]+)»',prompt)
                if wrong:prompt=f'Напиши слово правильно: «{wrong.group(1)}».'
                open_answer=True
            if re.search(r'(?:составь|собери)\s+слово\s+из\s+(?:слогов|букв|фрагментов|частей)',prompt,re.IGNORECASE):
                q['inputKind']='wordAssembly'
                open_answer=True
            if open_answer:
                if expected=='H₂O':expected='H2O';aliases+=['H₂O']
                q['answerMode']='number' if numeric else 'text'
                q['expectedAnswer']=expected
                q['acceptedAnswers']=[expected]+aliases
                q['prompt']=prompt
            else:q['answerMode']='choice'
