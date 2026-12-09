// SPDX-License-Identifier: MIT
pragma solidity 0.8.30;

import "../contracts/BatchEventRegistry.sol";

// No external test libraries are required.
contract ForeignWriter {
    function write(BatchEventRegistry registry) external {
        registry.register(bytes16(uint128(1)), bytes16(uint128(2)), bytes32(uint256(3)));
    }
}

contract BatchEventRegistryTest {
    function testRegisterAndRead() public {
        BatchEventRegistry registry = new BatchEventRegistry();
        registry.register(bytes16(uint128(1)), bytes16(uint128(2)), bytes32(uint256(3)));
        (bool exists, bytes16 batchId, bytes32 digest, uint256 atBlock) = registry.getRegistration(bytes16(uint128(2)));
        require(exists && batchId == bytes16(uint128(1)) && digest == bytes32(uint256(3)));
        require(atBlock == block.number);
    }

    function testIdenticalRetryIsIdempotent() public {
        BatchEventRegistry registry = new BatchEventRegistry();
        registry.register(bytes16(uint128(1)), bytes16(uint128(2)), bytes32(uint256(3)));
        registry.register(bytes16(uint128(1)), bytes16(uint128(2)), bytes32(uint256(3)));
    }

    function testHashCannotBeReplaced() public {
        BatchEventRegistry registry = new BatchEventRegistry();
        registry.register(bytes16(uint128(1)), bytes16(uint128(2)), bytes32(uint256(3)));
        try registry.register(bytes16(uint128(1)), bytes16(uint128(2)), bytes32(uint256(4))) { revert("replacement allowed"); }
        catch (bytes memory reason) { require(bytes4(reason) == BatchEventRegistry.RegistrationConflict.selector); }
    }

    function testBatchCannotBeReplaced() public {
        BatchEventRegistry registry = new BatchEventRegistry();
        registry.register(bytes16(uint128(1)), bytes16(uint128(2)), bytes32(uint256(3)));
        try registry.register(bytes16(uint128(4)), bytes16(uint128(2)), bytes32(uint256(3))) { revert("replacement allowed"); }
        catch (bytes memory reason) { require(bytes4(reason) == BatchEventRegistry.RegistrationConflict.selector); }
    }

    function testOnlyWriterCanRegister() public {
        BatchEventRegistry registry = new BatchEventRegistry();
        ForeignWriter other = new ForeignWriter();
        try other.write(registry) { revert("unauthorized write allowed"); }
        catch (bytes memory reason) { require(bytes4(reason) == BatchEventRegistry.Unauthorized.selector); }
    }

    function testUnknownEventIsAbsent() public {
        BatchEventRegistry registry = new BatchEventRegistry();
        (bool exists,,,) = registry.getRegistration(bytes16(uint128(2)));
        require(!exists);
    }
}
