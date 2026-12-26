package com.huhutalk.client.assist;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AskAiToolsTest {
    static final String CALL = """
        {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":"ignored",
        "tool_calls":[{"id":"call_13","type":"function","function":{"name":"lookup_huhutalk",
        "arguments":"{\\"topic\\":\\"animations\\",\\"state\\":true}"}}]}}]}
        """;
    static class Reader implements AskAiTools.Lookup {
        boolean active=true;
        int reads;
        public Set<String> topics(){return Set.of("animations");}
        public String read(String t,boolean state){reads++;return active ? "local=on" : null;}
    }
    @Test public void strictContract() {
        var topics=new Reader().topics();
        assertTrue(AskAiTools.parse(CALL,topics).get(0).state());
        for(String s : List.of("{}",CALL.replace("lookup_huhutalk","write"),
                CALL.replace("animations","key"),CALL.replace("true","1"),
                CALL.replace("true","true,\\\"other\\\":0"),CALL.replace("call_13","../1"),
                CALL.replace("tool_calls","length"),CALL.replace("}}]}}]","}},{}]}}]")))
            assertNull(s,AskAiTools.parse(s,topics));
    }
    private CompletableFuture<AskAiClient.Reply> run(Reader r,Executor client,List<JsonObject> requests,int code,String body){
        var json=new JsonObject(); json.add("messages",new JsonArray());
        return AskAiTools.run(json,r,client,input -> {
            requests.add(input);
            return CompletableFuture.completedFuture(new AskAiTools.Result(code,body));
        },result-> AskAiClient.parseReply(result.code(),result.body()));
    }
    @Test public void repeatedCallNeverStartsThirdRequest(){
        var r=new Reader();var sent=new ArrayList<JsonObject>();
        run(r,Runnable::run,sent,200,CALL).join();
        assertEquals(2,sent.size());assertEquals(1,r.reads);
        assertTrue(sent.get(0).has("tools"));assertFalse(sent.get(1).has("tools"));
        assertFalse(sent.get(1).toString().contains("ignored"));
        var messages=sent.get(1).getAsJsonArray("messages");
        assertEquals("call_13",messages.get(1).getAsJsonObject().get("tool_call_id").getAsString());
    }
    @Test public void deniedOrBillingFailureNoContinuation(){
        for(int code:List.of(200,401,402,429,500)){
            var r=new Reader();r.active=false;
            var sent=new ArrayList<JsonObject>();
            run(r,Runnable::run,sent,code,CALL).join();
            assertEquals(1,sent.size());
            if(code!=200)assertEquals(0,r.reads);
        }
        var sent=new ArrayList<JsonObject>();
        run(null,Runnable::run,sent,200,CALL).join();
        assertEquals(1,sent.size());assertFalse(sent.get(0).has("tools"));
    }
    @Test public void cancelledBeforeReading(){
        var r=new Reader();var sent=new ArrayList<JsonObject>();var tasks=new ArrayList<Runnable>();
        run(r,tasks::add,sent,200,CALL).cancel(true);
        tasks.get(0).run();
        assertEquals(0,r.reads);assertEquals(1,sent.size());
    }
    @Test public void twoLookupsShareOneContinuationAndOneLocalRead(){
        var json=JsonParser.parseString(CALL).getAsJsonObject();
        var calls=json.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message").getAsJsonArray("tool_calls");
        var other=calls.get(0).getAsJsonObject().deepCopy();
        calls.add(other);
        var states=new ArrayList<Boolean>();
        var r=new Reader(){
            public String read(String t,boolean state){states.add(state);return state?"local":"help";}
        };
        assertNull(AskAiTools.parse(json.toString(),r.topics()));
        other.addProperty("id","call_14");
        var sent=new ArrayList<JsonObject>();
        run(r,Runnable::run,sent,200,json.toString()).join();
        assertEquals(List.of(true,false),states);
        assertEquals(2,sent.size());
        assertEquals(3,sent.get(1).getAsJsonArray("messages").size());
        calls.add(JsonParser.parseString("{}"));
        assertNull(AskAiTools.parse(json.toString(),r.topics()));
    }
}
