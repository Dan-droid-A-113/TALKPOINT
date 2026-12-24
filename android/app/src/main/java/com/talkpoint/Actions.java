package com.talkpoint;

import com.google.ai.edge.litertlm.OpenApiTool;

import java.util.Arrays;
import java.util.List;

/**
 * The only actions the on-device model may choose. Each is described in the OpenAPI JSON form the
 * model was trained on. The model never runs anything itself: TalkService reads its choice and
 * carries it out, and nothing that sends a message or starts a call happens without the user.
 */
final class Actions {

    static final String SYSTEM =
            "You are a model that can do function calling with the following functions";

    /** For models that weren't made only for choosing functions. */
    static final String GENERAL = "You turn what a person says to their Android phone into exactly one function call. "
            + "Choose the function that does what they asked, and copy names and words exactly as they said them. If no function fits, reply with only the word: none";

    /** A declared action. execute() is never used: Talkpoint runs actions itself. */
    private static final class Declared implements OpenApiTool {
        private final String json;
        Declared(String json) { this.json = json; }
        @Override public String getToolDescriptionJsonString() { return json; }
        @Override public String execute(String paramsJson) { return "{}"; }
    }

    private static Declared d(String json) { return new Declared(json.replace('\'', '"')); }

    static final List<OpenApiTool> ALL = Arrays.asList(
            d("{'name':'open_app','description':'Opens an app on the phone.','parameters':{'type':'object',"
                    + "'properties':{'app':{'type':'string','description':'App name, like WhatsApp, Camera or YouTube'}},"
                    + "'required':['app']}}"),
            d("{'name':'send_whatsapp','description':'Writes a WhatsApp message to a contact.','parameters':{'type':'object',"
                    + "'properties':{'contact':{'type':'string','description':'Contact name'},"
                    + "'message':{'type':'string','description':'The message text'}},"
                    + "'required':['contact','message']}}"),
            d("{'name':'call_contact','description':'Calls a contact.','parameters':{'type':'object',"
                    + "'properties':{'contact':{'type':'string','description':'Contact name'},"
                    + "'app':{'type':'string','enum':['phone','whatsapp'],'description':'Call with the phone or WhatsApp'}},"
                    + "'required':['contact']}}"),
            d("{'name':'phone_setting','description':'Turns on the flashlight or opens a phone setting.','parameters':{'type':'object',"
                    + "'properties':{'setting':{'type':'string','enum':['flashlight on','flashlight off','wifi','bluetooth',"
                    + "'mobile data','airplane mode','brightness','sound','battery','location']}},"
                    + "'required':['setting']}}"),
            d("{'name':'set_alarm','description':'Sets an alarm.','parameters':{'type':'object',"
                    + "'properties':{'hour':{'type':'integer','description':'Hour, 0 to 23'},"
                    + "'minute':{'type':'integer','description':'Minute, 0 to 59'}},"
                    + "'required':['hour']}}"),
            d("{'name':'set_timer','description':'Starts a countdown timer.','parameters':{'type':'object',"
                    + "'properties':{'minutes':{'type':'integer','description':'Length in minutes'}},"
                    + "'required':['minutes']}}"),
            d("{'name':'do_steps','description':'Does several things on screen in order, for requests that need more than one step.',"
                    + "'parameters':{'type':'object','properties':{'steps':{'type':'string',"
                    + "'description':'Short commands joined by then, like: open settings then tap bluetooth'}},"
                    + "'required':['steps']}}")
    );

    private Actions() {}
}
