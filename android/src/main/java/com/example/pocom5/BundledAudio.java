package com.example.pocom5;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import java.util.ArrayDeque;
import java.util.Arrays;

/** Plays only application assets. No TTS provider, microphone or network is used. */
final class BundledAudio {
    private final Context context;
    private final ArrayDeque<String> queue=new ArrayDeque<>();
    private MediaPlayer player;
    private Runnable finished;
    private int generation;
    BundledAudio(Context context) { this.context=context.getApplicationContext(); }
    void play(Runnable finished,String... names) {
        stop();this.finished=finished;queue.addAll(Arrays.asList(names));next(generation);
    }
    private void release() {
        if(player!=null) {player.setOnCompletionListener(null);player.setOnErrorListener(null);player.release();player=null;}
    }
    private AssetFileDescriptor recording(String name) throws java.io.IOException {
        try {return context.getAssets().openFd("audio/ru/"+name+".ogg");}
        catch(java.io.FileNotFoundException missing) {return context.getAssets().openFd("audio/ru/"+name+".wav");}
    }
    private void next(final int ticket) {
        if(ticket!=generation) return;
        release();
        String name=queue.poll();
        if(name==null) {complete();return;}
        try(AssetFileDescriptor file=recording(name)) {
            player=new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            player.setDataSource(file.getFileDescriptor(),file.getStartOffset(),file.getLength());
            player.setOnPreparedListener(media->{if(ticket==generation) media.start();});
            player.setOnCompletionListener(media->next(ticket));
            player.setOnErrorListener((media,what,extra)->{if(ticket==generation) stop();return true;});
            player.prepareAsync();
        } catch(Exception e) {android.util.Log.e("BundledAudio","Cannot play asset "+name,e);stop();}
    }
    private void complete() {
        Runnable callback=finished;finished=null;if(callback!=null) callback.run();
    }
    void stop() {generation++;queue.clear();release();complete();}
}
