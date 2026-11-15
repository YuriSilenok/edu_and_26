"""Russian noun forms for numeric question templates."""
def singular(n):return abs(n)%10==1 and abs(n)%100!=11

def form(n,one,few,many):
    n=abs(n)
    if 11<=n%100<=14:return many
    if n%10==1:return one
    if n%10 in (2,3,4):return few
    return many

def count(n,one,few,many):return f'{n} {form(n,one,few,many)}'
