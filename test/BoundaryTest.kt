package dev.suggestanywhere.localtest

import dev.suggestanywhere.firebase.*
import kotlinx.coroutines.runBlocking

fun main()= runBlocking {
    val eligible=EditorAccess.ELIGIBLE
    var response: ProviderReply=ProviderReply.Unavailable
    var available=true
    val adapter=SuggestAnywhereAdapter.local(object:Provider {
        override suspend fun ready(request:Operation)=available
        override suspend fun complete(request:Request)=response
    })
    val editor={EditorText.bounded("","after")}
    suspend fun generate()=adapter.generate(eligible,readEditor=editor)
    suspend fun revise()=adapter.revise(eligible,RevisionAction.SUBMITTED,"Draft",Instruction.Default)
    val blank=EditorText.bounded(null,null)
    check(blank.beforeCursor.isEmpty() && blank.afterCursor.isEmpty())
    val edges=EditorText.bounded("\uDE03"+"q".repeat(511),"q".repeat(511)+"\uD83D")
    check(edges.beforeCursor=="q".repeat(511) && edges.afterCursor=="q".repeat(511))
    check(adapter.generate(eligible){null}==Outcome.Refused(Refusal.EMPTY_EDITOR))
    check(generate()==Outcome.Unavailable(Origin.ON_DEVICE))
    response=ProviderReply.Failed;check(revise()==Outcome.Failed)
    response=ProviderReply.Invalid;check(revise()==Outcome.InvalidResponse)
    response=ProviderReply.Empty(Origin.ON_DEVICE);check(revise()==Outcome.Empty(Origin.ON_DEVICE))
    check(adapter.revise(eligible,RevisionAction.SUBMITTED,"Draft",null)==Outcome.Refused(Refusal.INVALID_REVISION))
    check(SuggestAnywhereAdapter.local().revise(eligible,RevisionAction.SUBMITTED,"Draft",Instruction.Default)==Outcome.Unavailable(Origin.ON_DEVICE))
    available=false;check(revise()==Outcome.Unavailable(Origin.ON_DEVICE));available=true
    val draft=Draft("1","A","Body")
    val list=listOf(draft,draft.copy(id="2"),draft.copy(id="3"))
    val invalid=listOf(draft.copy(id=" "),draft.copy(id="x".repeat(65)),draft.copy(preview=" "),
        draft.copy(preview="x".repeat(97)),draft.copy(body=" "))+
        listOf('\n','\r','\u2028','\u2029').map { draft.copy(preview="A"+it+"B") }
    for(bad in invalid) {
        response=ProviderReply.Value(Origin.ON_DEVICE,Payload.Drafts(1,list.dropLast(1)+bad.copy(id=if(bad.id=="1")"3" else bad.id)))
        check(generate()==Outcome.InvalidResponse)
    }
    response=ProviderReply.Value(Origin.ON_DEVICE,Payload.Revision(1," "));check(revise()==Outcome.InvalidResponse)
    response=ProviderReply.Value(Origin.ON_DEVICE,Payload.Drafts(1,list));check(revise()==Outcome.InvalidResponse)
    for(type in listOf<Int?>(null,0x21,0x71,0xd1,0x61)) {
        check(AndroidEditorGate.classify(type,0,true,false)!=eligible)
    }
    check(AndroidEditorGate.classify(1,0,false,false)==EditorAccess.NO_EDITOR)
    check(manualScreenTarget(1,"sample",-1,1 or 0x80000,0,false)!=null)
    val session=EditorSession(EditorTarget(1,"a",-1,1))
    val other=EditorSession(session.target)
    val state=CaptureSession<ByteArray>({0L}){it.fill(0)}
    check(state.readyFrame(null)==null);check(state.readyFrame(session)==null)
    state.start(session,false);state.focus(other)
    check(!state.sampling(other));check(!state.receive(byteArrayOf(1),other))
    state.start(session,false);check(!state.sampling(other));check(state.receive(byteArrayOf(1),session))
    check(state.readyFrame(other)==null);check(state.readyFrame(session)!=null)
    check(!state.consumeInsert(other));check(state.send(other)==null)
    val img=checkNotNull(state.send(session));check(!state.sending(other,img));check(!state.sending(session,byteArrayOf(1)))
    check(state.complete(session,img));check(!state.consumeInsert(other));check(state.consumeInsert(session))
    println("PASS bounded editor text, invalid drafts, operation mismatch, protected inputs, synthetic schema edges, and editor-session isolation")
}
