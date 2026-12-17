

package impl.analysis;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import impl.ir.*;

public class CFGraph {
    Map<BasicBlock, BlockNode> nodes = new HashMap<>();
    List<BasicBlock> reachables = new ArrayList<>();

    public class BlockNode {
        BasicBlock block;
        Boolean reachable = false;
        List<BasicBlock> predecessor = new ArrayList<>();
        List<BasicBlock> successor = new ArrayList<>();

        BlockNode(BasicBlock block){
            this.block = block;
        }
    }

    public CFGraph(Function function){
        for(BasicBlock block: function.blocks()){
            nodes.put(block, new BlockNode(block));
        }
        for(BasicBlock block: function.blocks()){
            if(block.terminator() instanceof Instruction.Branch branch){
                BlockNode self = nodes.get(block);
                for(BasicBlock target_raw : branch.targets()){
                    BlockNode target = nodes.get(target_raw);
                    self.successor.add(target_raw);
                    target.predecessor.add(block);
                }
            }
        }

        BasicBlock entry = function.entry();
        Deque<BasicBlock> pending = new ArrayDeque<>();
        pending.push(entry);
        while (!pending.isEmpty()) {
            BasicBlock block = pending.pop();
            BlockNode node = nodes.get(block);
            if (node.reachable) continue;
            node.reachable = true;
            reachables.add(block);
            for (int i = node.successor.size() - 1; i >= 0; i--) {
                pending.push(node.successor.get(i));
            }
        }
    }

    public List<BasicBlock> predecessors(BasicBlock block){
        return List.copyOf(this.nodes.get(block).predecessor);
    }

    public List<BasicBlock> successors(BasicBlock block){
        return List.copyOf(this.nodes.get(block).successor);
    }

    public List<BasicBlock> reachableBlocks(){
        return List.copyOf(reachables);
    }

    public boolean isReachable(BasicBlock block){
        BlockNode node = nodes.get(block);
        if(node == null) return false;
        return node.reachable;
    }

}
