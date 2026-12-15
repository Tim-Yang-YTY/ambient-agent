"""One-shot offline test server. Run immediately before LiveSocketReplayKt."""
import asyncio, json, websockets

async def main():
    done = asyncio.Event()
    async def handle(ws):
        async def send(kind, **extra):
            await ws.send(json.dumps(dict(type=kind,**extra)))
        await send("session.created")
        cfg=json.loads(await ws.recv())
        assert cfg["type"]=="session.update" and cfg["session"]["modalities"]==["text"]
        await send("session.updated")
        data=json.loads(await ws.recv())
        assert data["type"]=="conversation.item.create"
        assert json.loads(data["item"]["content"][0]["text"])["controls"][1]["label"]=="显示和亮度"
        assert json.loads(await ws.recv())["type"]=="response.create"
        for part in ['{"id":2,', '"hint":"点显示和亮度"}']:
            await send("response.text.delta",delta=part)
        await send("response.done")
        done.set()
    async with websockets.serve(handle,"127.0.0.1",19281):
        await asyncio.wait_for(done.wait(),12)
asyncio.run(main())
