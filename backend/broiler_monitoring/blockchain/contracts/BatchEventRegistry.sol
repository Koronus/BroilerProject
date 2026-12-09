// SPDX-License-Identifier: MIT
pragma solidity 0.8.30;

/// @notice Stores SHA-256 digests computed by the application, never business data.
contract BatchEventRegistry {
    struct Registration {
        bool exists;
        bytes16 batchId;
        bytes32 eventHash;
        uint256 registeredBlock;
    }

    address public writer;
    mapping(bytes16 => Registration) private registrations;

    error Unauthorized();
    error RegistrationConflict();
    error InvalidIdentifier();
    event HashRegistered(bytes16 indexed batchId, bytes16 indexed eventId, bytes32 eventHash);

    constructor() { writer = msg.sender; }

    function register(bytes16 batchId, bytes16 eventId, bytes32 eventHash) external {
        if (msg.sender != writer) revert Unauthorized();
        if (batchId == bytes16(0) || eventId == bytes16(0)) revert InvalidIdentifier();
        Registration storage current = registrations[eventId];
        if (current.exists) {
            if (current.batchId != batchId || current.eventHash != eventHash) revert RegistrationConflict();
            return;
        }
        registrations[eventId] = Registration(true, batchId, eventHash, block.number);
        emit HashRegistered(batchId, eventId, eventHash);
    }

    function getRegistration(bytes16 eventId) external view returns (bool, bytes16, bytes32, uint256) {
        Registration memory current = registrations[eventId];
        return (current.exists, current.batchId, current.eventHash, current.registeredBlock);
    }
}
