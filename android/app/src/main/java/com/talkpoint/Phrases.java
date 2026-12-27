package com.talkpoint;

/** The page "Things to say": one sheet for each kind. What stands in quotes is really understood, a test looks after that (CP.java). [feature: controls page] */
final class Phrases {

    private Phrases() {}

    static final String[][] ALL = {
            {"Messages and calls", "“text Rahul I'll be late”", "“open Dad on WhatsApp”", "“SMS Dad I'm outside”", "“reply on my way”", "“call Mum”, “video call Mum”", "“stop” cancels it before it goes"},
            {"Search and play", "“search on YouTube corridor crew”", "“play Arijit Singh on Spotify”", "“order biryani on Swiggy”", "“search Amazon for earbuds”", "“google how to tie a tie”", "“what's the weather today”"},
            {"Reels, videos and music", "“next reel”, “previous reel”", "“pause”, “next song”, “volume 50”", "“rewind 30 seconds”, “skip ahead a minute”", "“increase volume by 5%”, “alarm volume 80%”", "“ringtone down by 10%”, “mute notifications”", "“what's my volume”"},
            {"Tap things", "“tap Send”, “open WhatsApp”", "“show numbers”, then a number", "“show grid”, a number to zoom, then “tap”", "“scroll down until you see contact us”", "“look at the screen”", "“select the latest 3 photos”", "“cancel”"},
            {"Move around", "“scroll down”, “scroll up a lot”", "“zoom in on the top left”, then “more”", "“swipe left”", "“go back”, “go home”", "“recent apps”, “notifications”, “quick settings”"},
            {"Write", "“type see you at five”", "“type” and whole paragraphs, one tongue click ends it", "“backspace 5 times”, “delete the last 3 words”", "“replace tomorrow with today”, “I meant Lakshmi”", "“new line”, “next box”", "“select all”, “copy that”, “cut that”, “paste”", "“go to the end of the text”, “go after meeting”", "“show words”, then “delete 4”", "“undo”, “redo”, “clear text”", "“type my roll number”", "“show keyboard”, “hide keyboard”", "“send”"},
            {"Your laptop", "“open WhatsApp on my laptop”", "“laptop, open Spotify”", "“volume up on my laptop”, “lock my laptop”", "“open WhatsApp on my phone” is for this phone", "“pair my laptop”, once"},
            {"TV and fan", "“pair the TV”, “pair the fan”", "“turn on the TV”, “TV volume up 5”", "“channel 205”, “fan speed 3”"},
            {"Class and meetings", "“I'm in class until 2 pm”", "“I have class on weekdays from 9 am to 4 pm”", "“class mode off”", "“what did I miss”", "“exam mode until 1 pm”: no calls, alarms or sounds"},
            {"Short follow-ups, for a minute after", "“read Rahul's last message”, then “tell him I'm on my way”", "“call him back”, “open his chat”", "“brightness 60”, then “a bit less” or “make it 40%”", "“too bright”, “too loud”", "“add milk to my list”, then “add bread too”"},
            {"Two things at once, and several steps", "“brightness 30% and start a 20-minute timer”", "“turn off Wi-Fi and Bluetooth”", "“open camera then take a photo”", "“when I say good night, turn off the torch then go home”", "“do that again”, “undo that”", "“record action”, then “commit” and its name", "“ultra”, and one whole task"},
            {"Stop and silence", "“panic” silences everything", "“don't send that”, “ignore what I said”", "Swipe Talkpoint's words up to stop, hold them for silence", "“always ask before messaging Rahul”", "“that was wrong”"},
            {"Messages for later", "“text Dad at 5 pm that I'm leaving”", "“in 10 minutes text Rahul come down”", "“cancel my scheduled messages”", "“read Dad's last message”"},
            {"Notes and lists", "“note that the assignment is due Friday”", "“read my notes”", "“add milk and eggs to my list”", "“what's on my list”"},
            {"Going places", "“navigate to the airport”", "“nearest petrol pump”", "“book an Uber to MG Road”"},
            {"Quick things", "“remind me to call Mum at 6 pm”", "“take a photo”, “take a selfie”", "“brightness 40%”, “make it a bit dimmer”", "“what time is it”, “battery level”", "“what's 15 percent of 200”", "“read my notifications”", "“turn on Bluetooth”", "“lock phone”, “take screenshot”"},
            {"Cursor", "“show cursor”", "“up”, “down a bit”, “left a lot”", "“tap”, “long press”, “double tap”"},
            {"Listening", "“help”", "“go to sleep”, “wake up”", "“check for updates”", "“open controls”, “make a backup”", "“change AI model”"}};
}
