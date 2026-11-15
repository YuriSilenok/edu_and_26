package com.example.pocom5;

final class RussianText {
    static String quantity(long number,String one,String few,String many){
        long n=Math.abs(number),last=n%10,lastTwo=n%100;
        String word=lastTwo>=11&&lastTwo<=14?many:last==1?one:last>=2&&last<=4?few:many;
        return number+" "+word;
    }
}
