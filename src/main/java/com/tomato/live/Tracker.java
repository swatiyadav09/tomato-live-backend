package com.tomato.live;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.*;
import java.util.concurrent.*;

@Component
class Tracker {
 private final Map<String,CopyOnWriteArrayList<SseEmitter>> streams=new ConcurrentHashMap<>();
 SseEmitter subscribe(String orderId,Object snapshot){
  SseEmitter e=new SseEmitter(0L);
  var list=streams.computeIfAbsent(orderId,k->new CopyOnWriteArrayList<>());
  list.add(e);
  e.onCompletion(()->list.remove(e)); e.onTimeout(()->list.remove(e)); e.onError(x->list.remove(e));
  send(e,list,"connected",snapshot);
  return e;
 }
 /** Sends only after the surrounding transaction commits. */
 void publish(String orderId,String event,Object data){
  Runnable task=()->{var list=streams.get(orderId); if(list!=null)for(SseEmitter e:list)send(e,list,event,data);};
  if(TransactionSynchronizationManager.isSynchronizationActive())
   TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void afterCommit(){task.run();}});
  else task.run();
 }
 private void send(SseEmitter e,List<SseEmitter> list,String event,Object data){
  try{e.send(SseEmitter.event().name(event).data(data));}catch(Exception x){list.remove(e);}
 }
}
